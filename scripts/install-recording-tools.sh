#!/usr/bin/env bash
# The Ubuntu 24.04 runner also configures vendor feeds. An outage there
# should not prevent the recording checks from installing Ubuntu packages.
set -euo pipefail

sources=/etc/apt/sources.list.d/ubuntu.sources
if [[ ! -s "$sources" ]]; then
    sources=/etc/apt/sources.list
fi
apt_options=(-o "Dir::Etc::sourcelist=$sources" -o Dir::Etc::sourceparts=-)
apt-get "${apt_options[@]}" update
apt-get "${apt_options[@]}" install -y "$@"
