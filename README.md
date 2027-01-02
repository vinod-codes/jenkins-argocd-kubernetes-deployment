# Deploy to Kubernetes Using Jenkins + ArgoCD GitOps

![Java 17](https://img.shields.io/badge/Java-17-ED8B00?logo=openjdk&logoColor=white)
![Maven 3.9](https://img.shields.io/badge/Maven-3.9-C71A36?logo=apachemaven&logoColor=white)
![Kubernetes](https://img.shields.io/badge/Kubernetes-326CE5?logo=kubernetes&logoColor=white)
![ArgoCD 3.6](https://img.shields.io/badge/ArgoCD-3.6-EF7B4D?logo=argo&logoColor=white)
![Jenkins LTS](https://img.shields.io/badge/Jenkins-2.580.3-D24939?logo=jenkins&logoColor=white)
![SonarQube 26.12](https://img.shields.io/badge/SonarQube-26.12-4E9BCD?logo=sonarqube&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-2496ED?logo=docker&logoColor=white)
![Status](https://img.shields.io/badge/Deployment-not%20yet%20deployed-lightgrey)

An end-to-end CI/CD and GitOps pipeline: a Java registration app is built and
tested by Jenkins, scanned by SonarQube, packaged as a Docker image, and
deployed to Amazon EKS — where ArgoCD keeps the cluster in sync with Git.

> **Status: not yet deployed.** The app, pipelines, manifests and setup
> scripts in this repository have been written and tested locally (see
> [Testing](#testing)), but no AWS resources have been provisioned, no
> Jenkins pipeline has run, and no ArgoCD sync has happened yet. Screenshots
> and deployment evidence will be added after the first real run. Nothing in
> this README claims a deployment happened.

## Contents

- [Architecture](#architecture)
- [How it works](#how-it-works)
- [What was fixed vs the 2023 reference guide](#what-was-fixed-vs-the-2023-reference-guide)
- [Prerequisites](#prerequisites)
- [Repository structure](#repository-structure)
- [Setup](#setup)
- [Deployment](#deployment)
- [Build-loop prevention](#build-loop-prevention)
- [Rollback](#rollback)
- [Testing](#testing)
- [Screenshots](#screenshots)
- [Troubleshooting](#troubleshooting)
- [Cleanup](#cleanup)
- [Estimated AWS costs](#estimated-aws-costs)
- [Author](#author)

## Architecture

```mermaid
flowchart LR
    Dev["Developer"] -->|"git push"| GH[("GitHub")]
    GH -->|"webhook / Poll SCM"| CI["Jenkins CI<br/>register-app-ci"]
    CI -->|"mvn test"| Tests["Unit Tests"]
    CI -->|"scan"| SQ["SonarQube"]
    CI -->|"docker build + push"| DH[("Docker Hub")]
    CI -->|"trigger"| CD["Jenkins CD<br/>GitOps-register-app-cd"]
    CD -->|"update image tag [skip ci]"| GH
    GH -->|"watch"| ARGO["ArgoCD"]
    ARGO -->|"sync"| EKS[("Amazon EKS")]
    EKS -->|"LoadBalancer"| User["Users"]
```

## How it works

1. A developer pushes code to GitHub.
2. The Jenkins CI job (`register-app-ci`, see `Jenkinsfile`) checks out the
   code, runs `mvn clean test`, analyses it with SonarQube and enforces the
   quality gate.
3. If the gate passes, Jenkins builds the Docker image, scans it with
   Trivy (fixable HIGH/CRITICAL findings block the push), and pushes it
   to Docker Hub. In the cluster, a CPU HorizontalPodAutoscaler scales
   the deployment between 2 and 5 replicas.
4. Jenkins triggers the CD job (`GitOps-register-app-cd`, see
   `Jenkinsfile.cd`), which updates the image tag in `k8s/deployment.yaml`
   and pushes the change back to GitHub.
5. ArgoCD watches this repository. It detects the manifest change and syncs
   it into the EKS cluster automatically (prune + self-heal enabled).
6. The new version rolls out with a zero-downtime rolling update, and the
   readiness probe on `/health` only sends traffic once the pod is ready.

## What was fixed vs the 2023 reference guide

This project follows a 2023 community guide for deploying to Kubernetes
with Jenkins and ArgoCD, but the guide is outdated and several of its steps
are unsafe. The fixes:

| Reference guide (2023) | This project |
|---|---|
| kubectl 1.27.1 pinned | kubectl installed from the official stable channel |
| ArgoCD CLI v2.4.7 pinned | ArgoCD CLI from the latest GitHub release (v3.6.6 as of 10 Dec 2026; there is no 3.6.5 — its release build failed) |
| SonarQube 9.9.0 | SonarQube Community Build 26.12.0.136340 (Dec 2026; needs a full JDK 21+) |
| Jenkins on Java 17 | Jenkins on Java 21 (LTS 2.580.3 needs Java 21 or 25; Java 17 unsupported since 2.555.1). The 2.580 LTS line is supported until the next LTS baseline ships (expected 6 Jan 2027 — no LTS release is planned for December 2026) — check for the new LTS before a fresh install. |
| IAM role with **AdministratorAccess** | Scoped policy in `iam/eksctl-policy.json` — no AdministratorAccess |
| GitHub **password** for repo access | GitHub personal access token (passwords no longer work) |
| SonarQube DB password written in the guide | Read from `SONAR_DB_PASSWORD`, never stored in a file |
| 3 x t2.small nodes | 2 x t3.small nodes (cheaper, enough for the demo) |
| No probes or resource requests in manifests | Readiness + liveness + startup probes, requests and limits, non-root containers with a read-only root filesystem, dropped capabilities and no privilege escalation |
| Both pods evicted at once during a node drain; pods reachable on any port | PodDisruptionBudget keeps one pod serving through voluntary disruptions; NetworkPolicy allows ingress on 8080 only and egress for DNS only (needs a policy-enforcing CNI) |
| GitOps Jenkinsfile with hardcoded author name/email and no loop protection | Git identity "Vinod G" with a parameterised email; commits carry `[skip ci]` and the job is configured to ignore them (see [Build-loop prevention](#build-loop-prevention)) |
| The guide's sample app is no longer available | The register app is implemented in `app/` in this repo |
| Sample app stores unbounded users and passwords of any length | In-memory store capped at 10,000 users (503 beyond), name/email/password length caps, salted PBKDF2 hashing, per-IP registration rate limiting (429 past 10/minute, so the expensive hash cannot be used as a CPU-amplification button), paged `/users` responses (`?limit=&offset=`, `X-Total-Count`), and hardening headers (`nosniff`, frame denial, `no-referrer`, a Content-Security-Policy on the form page) on every response |

## Prerequisites

- An AWS account with permission to create EKS clusters, EC2 instances and
  IAM roles. **Nothing is created automatically** — every resource in this
  project is created by running the scripts yourself.
- A GitHub account and a personal access token (classic PAT with `repo`
  scope). GitHub no longer accepts account passwords for git operations.
- A Docker Hub account and an access token.
- A local machine (or the bootstrap EC2 instance) with `git`, `curl` and
  `bash`. Java 17+ and Maven are needed only to build the app locally.
  (Jenkins and SonarQube themselves need Java 21 — see the setup scripts.)

## Repository structure

```
.
├── Jenkinsfile                 # CI pipeline: build, test, SonarQube, Docker, trigger CD
├── Jenkinsfile.cd              # CD pipeline: update image tag in Git, ArgoCD syncs it
├── sonar-project.properties    # SonarQube project settings
├── app/
│   ├── pom.xml                 # Maven build (Java 17, JUnit 6)
│   ├── Dockerfile              # Multi-stage build, non-root, /health healthcheck
│   └── src/
│       ├── main/java/com/vinodg/registerapp/   # RegisterApp, UserStore, User
│       ├── main/resources/static/index.html     # Registration form
│       └── test/java/com/vinodg/registerapp/    # Unit + HTTP tests
├── k8s/
│   ├── namespace.yaml          # register-app namespace
│   ├── deployment.yaml         # 2 replicas, probes, resource limits
│   ├── service.yaml            # LoadBalancer service on port 8080
│   ├── hpa.yaml                # CPU autoscaling, 2-5 replicas
│   ├── pdb.yaml                # PodDisruptionBudget: keep 1 pod up during drains
│   └── networkpolicy.yaml      # Ingress on 8080 only, egress for DNS only
├── argocd/
│   └── application.yaml        # ArgoCD Application (automated sync; kept
│                               # outside k8s/ so ArgoCD does not manage itself)
├── iam/
│   └── eksctl-policy.json      # Scoped IAM policy for eksctl (no AdministratorAccess)
├── docs/screenshots/           # SVG transcripts of real local runs
├── .gitignore
├── LICENSE
└── scripts/
    ├── setup-jenkins.sh        # Jenkins master + agent install
    ├── setup-sonarqube.sh      # SonarQube + PostgreSQL install
    ├── setup-eks.sh            # AWS CLI, kubectl, eksctl, cluster creation
    ├── install-argocd.sh       # ArgoCD install + cluster registration
    └── cleanup.sh              # Tears everything down
```

## Setup

### 1. Jenkins

Run `scripts/setup-jenkins.sh` on the Jenkins-Master EC2 instance (Ubuntu
24.04, t2.micro is enough for the master; the agent needs Docker, so use
t2.medium or larger for it). Then, in Jenkins:

- Set the built-in node executors to 0; create the `Jenkins-Agent` node
  (Permanent Agent, 2 executors, `/home/ubuntu`, label `Jenkins-Agent`,
  launch via SSH with the master's key).
- Manage Jenkins → Tools: add Maven `Maven3` and JDK `Java21`.
- Manage Jenkins → Credentials: add `github` (GitHub PAT),
  `dockerhub` (Docker Hub token) and `jenkins-sonarqube-token`
  (SonarQube token, created in step 2).
- Install plugins: Pipeline, Git, SonarQube Scanner, Docker Pipeline,
  Workspace Cleanup, Credentials Binding.
- Create the jobs: `register-app-ci` (pipeline script from SCM,
  `Jenkinsfile`) and `GitOps-register-app-cd` (pipeline script from SCM,
  `Jenkinsfile.cd`). Enable **Poll SCM** on the CI job (e.g. every minute:
  `* * * * *`) so pushes trigger builds.

### 2. SonarQube

Run `scripts/setup-sonarqube.sh` on its own EC2 instance (t3.medium,
Ubuntu 24.04). Set `SONAR_DB_PASSWORD` in the environment first — it is
never stored in the script. Open port 9000 in the security group, log in as
`admin`/`admin`, change the password, then create a global analysis token
named `jenkins-sonarqube-token` and add it to Jenkins. In Jenkins, add the
SonarQube server `sonarqube-server` (Manage Jenkins → System) pointing at
`http://<private-ip-of-sonarqube>:9000`, and the SonarQube Scanner tool
`sonarqube-scanner`.

### 3. EKS cluster

1. Create an IAM role for the bootstrap instance and attach
   `iam/eksctl-policy.json` to it. Do **not** attach AdministratorAccess.
2. Run `scripts/setup-eks.sh` on the bootstrap EC2 instance. It installs
   the AWS CLI, kubectl (latest stable) and eksctl, then creates the cluster
   `register-app` in `ap-south-1` with 2 x t3.small managed nodes.
3. Verify: `kubectl get nodes`.

### 4. ArgoCD

Run `scripts/install-argocd.sh` on the bootstrap server. It installs ArgoCD
in the `argocd` namespace, exposes `argocd-server` through a LoadBalancer,
and prints the initial admin password. Log in, change the password, connect
this repository (Settings → Repositories, type `git`, auth with username +
PAT), then apply the Application:

```bash
kubectl apply -f argocd/application.yaml
```

## Deployment

Push a change to `app/` on the `main` branch. Jenkins builds, tests, scans
and publishes the image, the CD job updates the tag in
`k8s/deployment.yaml`, and ArgoCD syncs the new version into the cluster.
Check the rollout:

```bash
kubectl get pods -n register-app
kubectl get svc -n register-app   # copy the LoadBalancer DNS name
```

Open `http://<loadbalancer-dns>:8080` — the registration form loads.
Register a user, then check `http://<loadbalancer-dns>:8080/users`.

## Build-loop prevention

The CD job commits to the same repository it checks out. Without protection,
that commit would trigger the job again, forever. Two guards stop it:

1. Every manifest-update commit ends with `[skip ci]`.
2. In the CD job configuration, enable the Git plugin behaviour **"Polling
   ignores commits with certain messages"** with the regex
   `.*\[skip ci\].*`.

The CI job is not affected: it watches `app/` changes and is triggered by
code pushes, not by manifest commits (the CD commit only touches
`k8s/deployment.yaml`).

## Rollback

**Option 1 — Git revert (recommended, the GitOps way):**

```bash
git log --oneline k8s/deployment.yaml        # find the last good commit
git revert <commit>                          # revert the tag update
git push origin main
```

ArgoCD detects the revert and syncs the previous image back automatically.

**Option 2 — kubectl (fast, manual):**

```bash
kubectl rollout undo deployment/register-app-deployment -n register-app
kubectl rollout status deployment/register-app-deployment -n register-app
```

Option 2 fixes the cluster immediately, but ArgoCD's self-heal will revert
it to whatever Git says on the next sync — so always follow up with a Git
revert (Option 1) to make the rollback permanent.

## Testing

Local tests (no cluster, no Jenkins, no AWS needed):

```bash
cd app
mvn clean test
```

The build needs a full JDK, not just a JRE: point `JAVA_HOME` at a JDK 17+
install before running Maven (e.g. `export JAVA_HOME=/path/to/jdk-17`).
With only a JRE on the `PATH` the build fails with
`release version 17 not supported`, because there is no compiler for Maven
to use — that is an environment problem, not a project problem.

Expected: 28 tests, 0 failures — validation rules (blank name, name normalisation (control/format characters stripped, repeated whitespace including non-breaking spaces collapsed), bad email (including dot-edge local parts, hyphen-edge domain labels and overlong 64-character domain labels),
short password, duplicate email, overlong name/email/password), salted
PBKDF2 password hashing (verify + per-user salt), JSON output including
control-character escaping, malformed form data, the 16 KB request-body
cap, the 10,000-user store cap, registration-order user listing, server
startup, concurrent duplicate registration (exactly one of 10 threads
registering the same email wins), and PORT parsing (invalid, blank and
out-of-range values fall back to 8080), the per-IP registration rate
limiter, and /users pagination (defaults, clamping, bad values, page
slicing). Verified 2 Jan 2027: 28 tests,
0 failures (screenshots below). In this sandbox Maven runs offline against a pre-populated local
repository (`-o -Dmaven.repo.local=$HOME/workspace/.m2`) because the sandbox
blocks Java TCP connections to Maven Central; on a Jenkins agent or a
developer machine with normal network access, plain `mvn clean test` works.
(Use `$HOME/...`, not `~/...`: bash does not expand `~` after `=` in a
command argument, so the `~/...` form silently falls back to an empty
default repository and the build fails.)

Live end-to-end check (re-run 15 Dec 2026, app built and run locally, hit
with curl — all passed, including the new pagination and Allow-header
behaviour):

```text
GET  /health                    -> 200 {"status":"ok","service":"register-app"}
POST /register (valid user)     -> 201 {"id":1,"name":"Vinod G","email":"vinod@example.com",...}
POST /register (bad email)      -> 400 {"error":"A valid email address is required."}
POST /register (duplicate mail) -> 400 {"error":"This email is already registered."}
GET  /users                     -> 200 [{"id":1,"name":"Vinod G","email":"vinod@example.com",...}]
GET  /users?limit=1&offset=0    -> 200 (one user, X-Total-Count: 1)
DELETE /users                   -> 405 (Allow: GET)
GET  /users/1                   -> 200 (the user)
GET  /users/99                  -> 404 {"error":"User not found."}
GET  /                          -> 200 (registration form)
```

No password or password hash appears in any API response.

Static checks run before every push:

```bash
python3 -c "import yaml,glob; [yaml.safe_load(open(f)) for f in glob.glob('k8s/*.yaml') + glob.glob('argocd/*.yaml')]"  # YAML parse
bash -n scripts/*.sh                                       # shell syntax
grep -rE "AKIA[0-9A-Z]{16}|ghp_[A-Za-z0-9]{20,}|password\s*=\s*['\"][^'\"]+['\"]" --exclude-dir=target . || true  # secrets scan
```

Not tested locally (needs real infrastructure, documented honestly):

- The Jenkins pipeline runs (no Jenkins here).
- ArgoCD sync and `kubectl apply` (no cluster here).
- Docker image build (no Docker daemon here).

## Screenshots

Real output from running the project locally on 2 Jan 2027 — the app, Maven
and the manifests on this machine. No cluster, no Jenkins, no AWS involved.
(The live API check ran on port 3109.)

### Unit tests — 28/28 pass (2 Jan 2027)

![Maven test run](docs/screenshots/01-tests.svg)

The 2 January 2027 run covers all 28 tests, including the new unpaired-surrogate and line-separator name test added that day (half of a truncated emoji stripped, U+2028/U+2029 collapsed to a space, whole emoji kept), the joiner-character name test (zero-width joiner/non-joiner kept in names, bidi overrides still stripped), the overlong email local-part test (a local part over the RFC 5321 limit of 64 characters is rejected), the non-breaking-space name normalisation test, plus the overlong
domain-label email test (see [Testing](#testing)).

### Live API check — the app running, hit with curl

![Live API check](docs/screenshots/02-live-api.svg)

### Static checks — manifests, shell syntax, secrets scan

![Static checks](docs/screenshots/03-static-checks.svg)

## Troubleshooting

| Problem | Fix |
|---|---|
| Jenkins agent shows offline | Check the SSH key in the agent credentials and that port 22 is open from the master to the agent's private IP. |
| `mvn: command not found` in Jenkins | Add the Maven tool named `Maven3` in Manage Jenkins → Tools. |
| SonarQube quality gate fails | Open the SonarQube project, read the failing condition (coverage, duplications, bugs), fix the code, push again. |
| ArgoCD app shows `OutOfSync` | Open the app in the ArgoCD UI, check the diff — usually a field ArgoCD does not manage (e.g. `kubectl.kubernetes.io/last-applied-configuration`). Use "Refresh" then "Sync". |
| Pods stuck in `ImagePullBackOff` | The image tag in `k8s/deployment.yaml` does not exist on Docker Hub. Check the CI job pushed it and that `DOCKERHUB_REPO` matches. |
| Pods stuck in `Pending` | The EKS node group may be out of capacity — check `kubectl describe pod` and the node group in the AWS console. |
| `argocd login` fails | Use the LoadBalancer DNS name (not the cluster IP) and the updated admin password, not the initial one. |
| CD job loops forever | The `[skip ci]` guard is missing — check the commit message and the "Polling ignores commits" regex in the job config. |

## Cleanup

```bash
bash scripts/cleanup.sh
```

This deletes the ArgoCD application, the workloads and the EKS cluster.
Then terminate the four EC2 instances (Jenkins-Master, Jenkins-Agent,
SonarQube, bootstrap) from the AWS console — the script prints the command
but does not run it, so nothing is deleted by accident.

## Estimated AWS costs

Rough figures for `ap-south-1` if the stack is left running (verify current
pricing in the AWS console before creating anything):

| Resource | Approx. cost |
|---|---|
| EKS control plane | ~$73/month |
| 2 x t3.small nodes | ~$30/month |
| 2 x t2.micro (Jenkins master + agent) | ~$17/month |
| 1 x t3.medium (SonarQube) | ~$30/month |
| 1 x t2.micro (bootstrap) | ~$8/month |
| LoadBalancers (app + ArgoCD) | ~$32/month |
| **Total** | **~$190/month** |

Delete everything with `scripts/cleanup.sh` as soon as you are done — the
EKS control plane and the load balancers charge even when idle.

## License

MIT — see [LICENSE](LICENSE).

## Author

**Vinod G**
