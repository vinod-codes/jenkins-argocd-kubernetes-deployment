// CI pipeline for the register app.
//
// Flow: checkout -> Maven build + unit tests -> SonarQube analysis + quality
// gate -> Docker build -> Trivy image scan (gate) -> push to Docker Hub ->
// trigger the CD pipeline
// (Jenkinsfile.cd), which updates the image tag in k8s/deployment.yaml and
// lets ArgoCD sync it into the cluster.
//
// Credentials used (create them in Jenkins first; nothing is hardcoded here):
//   github                 - GitHub personal access token (NOT a password)
//   dockerhub              - Docker Hub username + access token
//   jenkins-sonarqube-token - SonarQube global analysis token
//
// Required Jenkins plugins: Pipeline, Git, SonarQube Scanner, Docker Pipeline,
// Workspace Cleanup, Credentials Binding.
// Required tools in Manage Jenkins -> Tools: Maven3 (name "Maven3"), JDK 21
// (name "Java21"). Jenkins LTS 2.580.3+ needs Java 21 or 25.
pipeline {
    agent { label 'Jenkins-Agent' }

    parameters {
        string(name: 'DOCKERHUB_REPO', defaultValue: 'vinodg/register-app',
               description: 'Docker Hub repository for the app image')
    }

    environment {
        APP_DIR = 'app'
        IMAGE_TAG = "1.0.${env.BUILD_NUMBER}"
        SONAR_PROJECT_KEY = 'vinodg-register-app'
    }

    options {
        buildDiscarder(logRotator(numToKeepStr: '5'))
        timeout(time: 30, unit: 'MINUTES')
    }

    stages {
        stage('Cleanup Workspace') {
            steps {
                cleanWs()
            }
        }

        stage('Checkout from SCM') {
            steps {
                git branch: 'main',
                    credentialsId: 'github',
                    url: 'https://github.com/vinod-codes/jenkins-argocd-kubernetes-deployment.git'
            }
        }

        stage('Build & Test') {
            steps {
                dir("${APP_DIR}") {
                    sh 'mvn -B clean test'
                }
            }
        }

        stage('SonarQube Analysis') {
            steps {
                dir("${APP_DIR}") {
                    withSonarQubeEnv('sonarqube-server') {
                        // No `verify` here: the Build & Test stage already
                        // compiled the code and produced the Surefire
                        // reports Sonar reads, so re-running the whole
                        // lifecycle would only run every test twice.
                        sh 'mvn -B sonar:sonar'
                    }
                }
            }
        }

        stage('Quality Gate') {
            steps {
                // Without a timeout this stage waits forever if the
                // SonarQube webhook never arrives.
                timeout(time: 5, unit: 'MINUTES') {
                    waitForQualityGate abortPipeline: true
                }
            }
        }

        stage('Build Docker Image') {
            steps {
                dir("${APP_DIR}") {
                    sh "docker build -t ${params.DOCKERHUB_REPO}:${IMAGE_TAG} ."
                }
            }
        }

        // Scan the built image before anything is pushed: fixable
        // HIGH/CRITICAL findings fail the build (--ignore-unfixed
        // keeps CVEs with no patch yet from blocking forever). The
        // report is archived either way. Requires Trivy on the agent.
        stage('Trivy Image Scan') {
            steps {
                script {
                    def trivyStatus = sh(
                        script: "trivy image ${params.DOCKERHUB_REPO}:${IMAGE_TAG} --scanners vuln,secret,misconfig --exit-code 1 --ignore-unfixed --severity HIGH,CRITICAL -f table -o trivy-image-report.txt",
                        returnStatus: true)
                    archiveArtifacts artifacts: 'trivy-image-report.txt', allowEmptyArchive: true
                    if (trivyStatus != 0) {
                        error 'Trivy image scan found fixable HIGH/CRITICAL issues; see trivy-image-report.txt'
                    }
                }
            }
        }

        stage('Push Docker Image') {
            steps {
                withCredentials([usernamePassword(
                    credentialsId: 'dockerhub',
                    usernameVariable: 'DOCKER_USER',
                    passwordVariable: 'DOCKER_TOKEN')]) {
                    sh '''
                        echo "$DOCKER_TOKEN" | docker login -u "$DOCKER_USER" --password-stdin
                        docker push ${DOCKERHUB_REPO}:${IMAGE_TAG}
                        docker tag ${DOCKERHUB_REPO}:${IMAGE_TAG} ${DOCKERHUB_REPO}:latest
                        docker push ${DOCKERHUB_REPO}:latest
                    '''
                }
            }
        }

        stage('Trigger CD Pipeline') {
            steps {
                build job: 'GitOps-register-app-cd',
                      parameters: [string(name: 'IMAGE_TAG', value: "${IMAGE_TAG}")],
                      wait: false
            }
        }
    }

    post {
        always {
            sh 'docker logout || true'
        }
        success {
            echo "CI passed. Image ${params.DOCKERHUB_REPO}:${IMAGE_TAG} pushed; CD triggered."
        }
        failure {
            echo 'CI failed. Check the failing stage above.'
        }
    }
}
