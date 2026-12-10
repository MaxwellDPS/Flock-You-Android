#!/bin/bash
# Install the packages the builder and signer containers need (run as root at start-up).
# Shared by both services in docker-compose.yml.
set -euo pipefail

apt-get update && apt-get install -y \
  git curl wget unzip zip \
  python3 python3-pip python3-venv \
  openjdk-21-jdk \
  build-essential \
  libncurses5 libncurses5-dev \
  libssl-dev libffi-dev \
  zlib1g-dev libbz2-dev \
  libreadline-dev libsqlite3-dev \
  liblzma-dev libxml2-dev libxslt1-dev \
  ccache rsync \
  fontconfig \
  bc bison flex \
  libelf-dev \
  repo \
  gnupg2 \
  opensc pcscd pcsc-tools \
  yubikey-manager libykcs11-1 \
  usbutils \
  && rm -rf /var/lib/apt/lists/*

# Install step-cli (pinned version, verified against the release's checksums.txt)
if ! command -v step &>/dev/null; then
  STEP_DEB="step-cli_0.27.5-1_amd64.deb"
  STEP_SHA256="447fb6b66b4c240b2cf415c937584507f5b4b57e763c3e04f634c51a3fc55320"
  tmpdir="$(mktemp -d)"
  wget -q -O "${tmpdir}/${STEP_DEB}" \
    "https://github.com/smallstep/cli/releases/download/v0.27.5/${STEP_DEB}"
  echo "${STEP_SHA256}  ${tmpdir}/${STEP_DEB}" | sha256sum -c -
  dpkg -i "${tmpdir}/${STEP_DEB}"
  rm -f "${tmpdir}/${STEP_DEB}"
  rmdir "${tmpdir}"
  # NOTE: the kms plugin is downloaded by step itself; it is not checksum-pinned here.
  step plugin install kms || true
fi

# Start pcscd for YubiKey
service pcscd start || true

# Configure git
git config --global user.email "builder@local"
git config --global user.name "GrapheneOS Builder"
git config --global color.ui false
