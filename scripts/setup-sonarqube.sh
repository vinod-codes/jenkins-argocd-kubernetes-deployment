#!/usr/bin/env bash
# Sets up SonarQube on Ubuntu 24.04 with PostgreSQL.
# Based on the reference guide (DevOps-Project-16), updated:
#   - SonarQube 10.7.0.96327 (LTS-era release) instead of 9.9.0.65466.
#     Check https://www.sonarsource.com/products/sonarqube/downloads/ for a
#     newer LTS before a fresh install and update SONAR_VERSION below.
#   - PostgreSQL 16 (the guide used the distro default).
#   - The database password is read from the environment (SONAR_DB_PASSWORD),
#     never written into this script.
# Run on the SonarQube EC2 instance (t3.medium or larger) as a user with sudo.
set -euo pipefail

SONAR_VERSION="${SONAR_VERSION:-10.7.0.96327}"
SONAR_DB_PASSWORD="${SONAR_DB_PASSWORD:?Set SONAR_DB_PASSWORD before running this script.}"

echo "=== PostgreSQL ==="
sudo sh -c 'echo "deb http://apt.postgresql.org/pub/repos/apt $(lsb_release -cs)-pgdg main" > /etc/apt/sources.list.d/pgdg.list'
wget -qO- https://www.postgresql.org/media/keys/ACCC4CF8.asc | sudo tee /etc/apt/trusted.gpg.d/pgdg.asc > /dev/null
sudo apt update
sudo apt-get -y install postgresql-16 postgresql-contrib
sudo systemctl enable postgresql

sudo -u postgres psql -c "CREATE USER sonar WITH ENCRYPTED PASSWORD '${SONAR_DB_PASSWORD}';"
sudo -u postgres psql -c "CREATE DATABASE sonarqube OWNER sonar;"
sudo -u postgres psql -c "GRANT ALL PRIVILEGES ON DATABASE sonarqube TO sonar;"

echo "=== Java 17 ==="
sudo apt update
sudo apt install -y temurin-17-jdk || sudo apt install -y openjdk-17-jdk
/usr/bin/java --version

echo "=== Kernel tuning for SonarQube ==="
echo "sonarqube   -   nofile   65536" | sudo tee -a /etc/security/limits.conf
echo "sonarqube   -   nproc    4097" | sudo tee -a /etc/security/limits.conf
echo "vm.max_map_count=262144" | sudo tee -a /etc/sysctl.conf
sudo sysctl -p

echo "=== SonarQube ${SONAR_VERSION} ==="
cd /tmp
wget -q "https://binaries.sonarsource.com/Distribution/sonarqube/sonarqube-${SONAR_VERSION}.zip"
sudo apt install -y unzip
sudo unzip -q "sonarqube-${SONAR_VERSION}.zip" -d /opt
sudo mv "/opt/sonarqube-${SONAR_VERSION}" /opt/sonarqube

sudo groupadd sonar 2>/dev/null || true
sudo useradd -c "user to run SonarQube" -d /opt/sonarqube -g sonar sonar 2>/dev/null || true
sudo chown sonar:sonar /opt/sonarqube -R

sudo tee /opt/sonarqube/conf/sonar.properties > /dev/null <<EOF
sonar.jdbc.username=sonar
sonar.jdbc.password=${SONAR_DB_PASSWORD}
sonar.jdbc.url=jdbc:postgresql://localhost:5432/sonarqube
EOF
sudo chown sonar:sonar /opt/sonarqube/conf/sonar.properties
sudo chmod 600 /opt/sonarqube/conf/sonar.properties

sudo tee /etc/systemd/system/sonar.service > /dev/null <<'EOF'
[Unit]
Description=SonarQube service
After=syslog.target network.target

[Service]
Type=forking
ExecStart=/opt/sonarqube/bin/linux-x86-64/sonar.sh start
ExecStop=/opt/sonarqube/bin/linux-x86-64/sonar.sh stop
User=sonar
Group=sonar
Restart=always
LimitNOFILE=65536
LimitNPROC=4096

[Install]
WantedBy=multi-user.target
EOF

sudo systemctl daemon-reload
sudo systemctl start sonar
sudo systemctl enable sonar
sudo systemctl status sonar --no-pager || true

echo
echo "SonarQube is starting. Open http://<sonarqube-public-ip>:9000"
echo "(allow port 9000 in the security group). Default login is admin/admin;"
echo "change the password on first login, then create the"
echo "'jenkins-sonarqube-token' global analysis token and add it to Jenkins"
echo "as a Secret text credential with the same id."
