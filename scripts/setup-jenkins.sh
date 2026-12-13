#!/usr/bin/env bash
# Sets up Jenkins (master + agent) on Ubuntu 24.04.
# Based on the reference guide (DevOps-Project-16), updated for current versions:
#   - Jenkins installed from the debian-stable repo with the current
#     jenkins.io-2026.key signing key (the 2023 key in the guide no
#     longer signs the packages).
#   - Java 21: Jenkins LTS 2.580.3 and later need Java 21 or 25 — Java 17
#     has not worked since 2.555.1. (The guide used openjdk-17-jre; the JDK
#     is needed for Maven builds.)
#   - GitHub access uses a personal access token (PAT), never a password.
# Run on the Jenkins-Master EC2 instance as a user with sudo.
set -euo pipefail

echo "=== Jenkins Master setup ==="
sudo apt update
sudo apt upgrade -y
sudo hostnamectl set-hostname Jenkins-Master || true

sudo apt install -y openjdk-21-jdk git curl

# Jenkins LTS (stable) repository. The signing key rotates:
# jenkins.io-2026.key is current; the old 2023 key fails apt update
# with NO_PUBKEY.
sudo install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://pkg.jenkins.io/debian-stable/jenkins.io-2026.key \
  | sudo tee /etc/apt/keyrings/jenkins-keyring.asc > /dev/null
echo "deb [signed-by=/etc/apt/keyrings/jenkins-keyring.asc] https://pkg.jenkins.io/debian-stable binary/" \
  | sudo tee /etc/apt/sources.list.d/jenkins.list > /dev/null
sudo apt update
sudo apt install -y jenkins
sudo systemctl enable jenkins
sudo systemctl start jenkins
sudo systemctl status jenkins --no-pager || true

echo
echo "Initial admin password:"
sudo cat /var/lib/jenkins/secrets/initialAdminPassword
echo
echo "Open http://<jenkins-master-public-ip>:8080, install suggested plugins,"
echo "then create the admin user."
echo
echo "=== Agent node (run on the Jenkins-Agent EC2 instance) ==="
echo "  sudo apt update && sudo apt install -y openjdk-21-jdk docker.io git"
echo "  sudo usermod -aG docker \$USER   # log out and back in afterwards"
echo
echo "=== Then, in Jenkins ==="
echo "  1. Manage Jenkins -> Nodes -> Built-In Node -> set executors to 0."
echo "  2. New Node 'Jenkins-Agent' (Permanent Agent, 2 executors,"
echo "     remote root /home/ubuntu, label Jenkins-Agent, launch via SSH)."
echo "  3. Manage Jenkins -> Tools: add Maven 'Maven3' and JDK 'Java21'."
echo "  4. Manage Jenkins -> Credentials: add a GitHub PAT (kind: Username"
echo "     with password, id 'github') and a Docker Hub token (id 'dockerhub')."
echo "  5. Create the pipeline jobs 'register-app-ci' (Jenkinsfile) and"
echo "     'GitOps-register-app-cd' (Jenkinsfile.cd). See the README."
