#!/usr/bin/env bash
# Tears the project down. Run from the EKS-Bootstrap server.
# Everything here is a deletion — read it before running.
# The EC2 instances (Jenkins-Master, Jenkins-Agent, SonarQube, bootstrap)
# are NOT terminated by this script; terminate them from the AWS console or
# with the commented AWS CLI commands at the bottom.
set -euo pipefail

CLUSTER_NAME="${CLUSTER_NAME:-register-app}"
REGION="${REGION:-ap-south-1}"

echo "=== Remove the ArgoCD application and workloads ==="
kubectl delete -f k8s/argocd-application.yaml --ignore-not-found
kubectl delete -f k8s/ --ignore-not-found

echo "=== Delete the EKS cluster (this also removes its node group) ==="
eksctl delete cluster --name "${CLUSTER_NAME}" --region "${REGION}"

echo "=== Remove local Docker images ==="
docker rmi vinodg/register-app:1.0.0 vinodg/register-app:latest 2>/dev/null || true

echo
echo "Done. Remaining cost check: verify in the AWS console that the EKS"
echo "cluster, node group, load balancers and NAT resources are gone."
echo
echo "# To also terminate the EC2 servers, uncomment and run:"
echo "# aws ec2 terminate-instances --instance-ids <jenkins-master-id> <jenkins-agent-id> <sonarqube-id> <bootstrap-id> --region ${REGION}"
