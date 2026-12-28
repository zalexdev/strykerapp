#!/bin/bash

function deleting_packages_error() {
    echo "Error while removing VNC packages, please try removing them manually."
    exit 1
}

function deleting_vnc_files_error() {
    echo "Failed to delete some VNC files, please try to delete them manually."
    exit 1
}

# Packages apt would autoremove at this moment.
function orphans() {
    local plan
    plan=$(apt-get -s autoremove 2>/dev/null) || return 1
    printf '%s\n' "$plan" | awk '/^Remv /{print $2}'
}

export DEBIAN_FRONTEND=noninteractive

can_clean=1
before=$(orphans) || can_clean=0

# Desktop packages only. install_xfce.sh also asks for ca-certificates, curl, openssl
# and dbus, but the rest of the chroot depends on those: purging openssl takes pip,
# ruby and working TLS with it.
apt-get purge -y xvfb x11vnc xfce4 xfce4-session xfce4-panel xfdesktop4 \
    xfwm4 xfconf xfce4-terminal elementary-xfce-icon-theme dbus-x11 || deleting_packages_error

# Free the libraries the desktop pulled in, but leave alone whatever was already
# orphaned before: the chroot is shared with everything else the user installed.
if [ "$can_clean" = 1 ] && after=$(orphans); then
    leftovers=$(printf '%s\n' "$after" | grep -vxF -- "$before")
    if [ -n "$leftovers" ]; then
        # shellcheck disable=SC2086 # one package per word
        apt-get purge -y $leftovers || echo "Some unused desktop libraries were left installed."
    fi
fi

rm -rf /root/.config/xfce4 /root/.config/Thunar /root/.local/share/xfce4 \
    /root/.cache/xfce4 /root/.cache/sessions /root/.vnc /tmp/.X1-lock || deleting_vnc_files_error

# These can hold the user's own files, so only the empty ones go.
rmdir /root/Desktop /root/Documents /root/Downloads /root/Music /root/Pictures \
    /root/Public /root/Templates /root/Videos 2>/dev/null
exit 0
