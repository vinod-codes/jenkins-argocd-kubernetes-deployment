#!/usr/bin/env bash
# Sets up the EKS cluster with eksctl on an Ubuntu bootstrap server.
# Based on the reference guide (DevOps-Project-16), with these fixes:
#   - kubectl is installed from the official stable release channel instead
#     of the pinned 1.27.1 build from 2023.
#   - eksctl is installed from its latest GitHub release instead of "latest"
#     via an unpinned tarball (same source, explicit version printed).
#   - The IAM role NO LONGER uses AdministratorAccess. Attach the scoped
#     policy in iam/eksctl-policy.json instead — it covers the services eksctl
#     needs (EKS, EC2, CloudFormation, IAM for the cluster roles) and nothing
#     else. Review it before attaching; tighten it further for production.
#   - 2 x t3.small nodes instead of 3 x t2.small (cheaper, enough for this demo).
# Run on the EKS-Bootstrap EC2 instance as a user with sudo.
set -euo pipefail

CLUSTER_NAME="${CLUSTER_NAME:-register-app}"
REGION="${REGION:-ap-south-1}"

echo "=== AWS CLI v2 ==="
curl -s "https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip" -o /tmp/awscliv2.zip
sudo apt install -y unzip
unzip -q -o /tmp/awscliv2.zip -d /tmp
sudo /tmp/aws/install --update || sudo /tmp/aws/install
/usr/local/bin/aws --version

echo "=== kubectl (latest stable) ==="
curl -sL -o /tmp/kubectl "https://dl.k8s.io/release/$(curl -sL https://dl.k8s.io/release/stable.txt)/bin/linux/amd64/kubectl"
chmod +x /tmp/kubectl
sudo mv /tmp/kubectl /usr/local/bin/kubectl
kubectl version --client

echo "=== eksctl (latest release) ==="
EKSCTL_VERSION="$(curl -s https://api.github.com/repos/eksctl-io/eksctl/releases/latest | grep '"tag_name"' | cut -d'"' -f4)"
echo "Installing eksctl ${EKSCTL_VERSION}"
curl -sL "https://github.com/eksctl-io/eksctl/releases/download/${EKSCTL_VERSION}/eksctl_$(uname -s)_amd64.tar.gz" \
  | tar xz -C /tmp
sudo mv /tmp/eksctl /usr/local/bin/eksctl
eksctl version

echo "=== Create the cluster ==="
echo "Attach iam/eksctl-policy.json to this instance's IAM role first."
echo "(The reference guide attached AdministratorAccess — do not do that.)"
eksctl create cluster \
  --name "${CLUSTER_NAME}" \
  --region "${REGION}" \
  --node-type t3.small \
  --nodes 2 \
  --nodes-min 1 \
  --nodes-max 3 \
  --managed

kubectl get nodes
echo
echo "Cluster '${CLUSTER_NAME}' is ready. Next: run scripts/install-argocd.sh"
