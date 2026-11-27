#!/usr/bin/env bash
# Installs ArgoCD on the EKS cluster and registers the cluster with ArgoCD.
# Based on the reference guide (DevOps-Project-16), updated:
#   - ArgoCD CLI is installed from the latest GitHub release instead of the
#     pinned v2.4.7 binary from 2023.
#   - The ArgoCD manifests are applied from the stable branch, as in the guide.
#   - Repository access uses a GitHub personal access token, never an account
#     password (the guide used a GitHub password — GitHub no longer accepts
#     passwords for git operations).
# Run on the EKS-Bootstrap server with kubectl configured for the cluster.
set -euo pipefail

echo "=== Install ArgoCD ==="
kubectl create namespace argocd --dry-run=client -o yaml | kubectl apply -f -
kubectl apply -n argocd -f https://raw.githubusercontent.com/argoproj/argo-cd/stable/manifests/install.yaml
kubectl get pods -n argocd

echo "=== ArgoCD CLI (latest release) ==="
ARGOCD_VERSION="$(curl -s https://api.github.com/repos/argoproj/argo-cd/releases/latest | grep '"tag_name"' | cut -d'"' -f4)"
echo "Installing ArgoCD CLI ${ARGOCD_VERSION}"
curl -sL -o /tmp/argocd "https://github.com/argoproj/argo-cd/releases/download/${ARGOCD_VERSION}/argocd-linux-amd64"
chmod +x /tmp/argocd
sudo mv /tmp/argocd /usr/local/bin/argocd
argocd version --client

echo "=== Expose argocd-server ==="
kubectl patch svc argocd-server -n argocd -p '{"spec": {"type": "LoadBalancer"}}'
echo "Waiting for the LoadBalancer address..."
kubectl get svc argocd-server -n argocd

echo "=== Initial admin password ==="
kubectl -n argocd get secret argocd-initial-admin-secret \
  -o jsonpath="{.data.password}" | base64 -d
echo
echo "Log in at https://<argocd-loadbalancer-dns> as admin, change the"
echo "password, then connect this repository (Settings -> Repositories):"
echo "  Type: git, URL: https://github.com/vinod-codes/jenkins-argocd-kubernetes-deployment.git"
echo "  Auth: username + personal access token (never a password)."
echo
echo "Then create the Application from k8s/argocd-application.yaml:"
echo "  kubectl apply -f k8s/argocd-application.yaml"
echo
echo "Or, from the CLI (after 'argocd login <dns>'):"
echo "  argocd app create register-app --repo https://github.com/vinod-codes/jenkins-argocd-kubernetes-deployment.git \\"
echo "    --path k8s --dest-server https://kubernetes.default.svc --dest-namespace register-app \\"
echo "    --sync-policy automated --auto-prune --self-heal"
