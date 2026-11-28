radiopi
=======

radiopi is a small utility to conveniently play some web radio, e.g. on a Raspberry Pi.

Really, it consists of two parts:

### The backend

Originally is just a glorified bash script for command line usage.

This also has been ported to [Babashka](https://babashka.org/), a Fast native Clojure scripting runtime, which can be used alternatively.

### The frontend

A web frontend, a [Progressive Web App][progressive-web-app] written in good old PHP.



## Get Started / Installation

### Alternative A: Containerized version

* To try it out or for development, run `./run.sh`.

This is useful for frontend development, but a current limitation is that there's no audio from within the container.

TODO: Access audio from within container (container pulseaudio and host pipewire - this may be problematic lol)
TODO: Adjust the Dockerfile for production (copy files instead of mounting volume).

### Alternative B: Direct installation on host system

* Make sure to install dependencies:
    * babashka (optionally if you want to use that backend over bash)
    * ALSA sound system (probably already installed)
    * pulseaudio
    * vlc
    * fzf (optionally)
    * Webserver with PHP (for the frontend)
* Clone this repository
* Configure backend to your needs (I intentionally don't want want to support config files):
    * Extend $RADIO_STATION_LIST
    * Adjust $VLC_GAIN
    * Set (fallback) $ALSA_DEVICE
* Symlink backend to something nice like `/opt` and/or `~/bin`.
* Configure [frontend](./fontend/index.php):
    * Set `PATH_TO_RADIO_SCRIPT_BASH` and `PATH_TO_RADIO_SCRIPT_BABASHKA` to the correct script paths of the backend `radio.sh` and `radio.bb`
    * Set NO_VOLUME_HOSTS if you want to disable volume controls
* Configure webserver to be able to access system audio (i.e. add webserver user to `audio` group via `sudo usermod -aG audio www-data`)
* Create and join a common group to share state dir: `sudo groupadd radiopi && sudo usermod -aG radiopi $USER && sudo usermod -aG radiopi www-data`
* Create a state dir (if you don't it to be created in /tmp): `install -d -o "$USER" -g radiopi -m 2770 /var/lib/radiopi`
* If you want to use the scheduled alarm feature:
    * Install a cron service and create a crontab for the webserver user (e.g. `sudo -u www-data crontab -e`)
    * In systemd, disable the [private tmp directory][systemd-private-tmp] of the webserver (`PrivateTmp=false` in `sudo systemctl edit apache2`).
* Symlink [the frontend](./fontend/) to your webserver's document root


## Usage

For `radio.sh` or `radio.bb` respectively command line usage, refer to the `--help`.

Progressive web app usage should be self-explanatory once you opened the URL with a browser.


## Radio Stream URLs

You can find web radio stream URLs at these sites:
* https://streamurl.link
* https://www.radio-browser.info/


## Author

Philipp Moers – [Personal Website][philippmoers.de]


## License

This software is provided under the [MIT license](LICENSE.md).

[progressive-web-app]: https://de.wikipedia.org/wiki/Progressive_Web_App
[systemd-private-tmp]: https://www.freedesktop.org/software/systemd/man/systemd.exec.html#PrivateTmp=
[philippmoers.de]: https://philippmoers.de
