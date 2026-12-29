# rpmbuild -bb --define "app_version X" --define "stage_dir /path/to/out/stage" packaging/openfy.spec
Name:           openfy
Version:        %{app_version}
Release:        1
Summary:        Music from YouTube, with a small AI as your DJ
License:        GPL-3.0-or-later
URL:            https://github.com/MCOperatingSystem/Openfy
BuildArch:      noarch
Requires:       (java-21-openjdk or java-25-openjdk or java-17-openjdk or java-latest-openjdk or jre-21 or jre-17)
Requires:       alsa-lib
Recommends:     (pipewire-alsa or alsa-plugins-pulseaudio)
Recommends:     pulseaudio-utils

%global debug_package %{nil}
%global __jar_repack %{nil}
%global __requires_exclude ^osgi\\(|^mvn\\(

%description
Openfy plays music from YouTube. A small AI on your computer is the DJ: it
learns from what you skip. With playlists, and any song as an MP3.

%install
cp -a %{stage_dir}/. %{buildroot}/

%files
%license /usr/share/licenses/openfy/LICENSE
/usr/bin/openfy
/usr/share/openfy
/usr/share/applications/openfy.desktop
/usr/share/icons/hicolor/scalable/apps/openfy.svg
