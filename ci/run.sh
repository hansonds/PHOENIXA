pip install -q --break-system-packages websocket-client
TV=""; case "$1" in *tv*) TV=tv;; esac
mkdir -p smoke; adb shell settings put secure immersive_mode_confirmations confirmed
timeout 3300 python3 -u ci/drive.py pos$TV http://10.0.2.2:8096 hanson test1234 $TV 2>&1
sudo apt-get install -y -q imagemagick >/dev/null 2>&1; cd smoke; for f in *.png; do convert "$f" -resize 40% -quality 60 "${f%.png}.jpg" && rm "$f"; done
cd ..; git config user.name "PHOENIXA test"; git config user.email "test@example.invalid"; B=shots-${TV:-phone}
git checkout -q --orphan $B; git rm -rq --cached . ; git add -f smoke/*.jpg; git commit -qm shots; git push -qf origin $B && echo pushed $B
