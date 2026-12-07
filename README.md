# EasyDownIt - Android app (Kotlin)

Cyberpunk UI wali video downloader app. App khulte hi andar `yt-dlp + ffmpeg` aur ek chhota
server (127.0.0.1) background mein chalu ho jata hai. Alag server / Termux / hosting ki zarurat nahi.

* 360p se 4K tak quality choose, size MB mein, live percent + speed + ETA
* Video ya sirf audio (M4A / MP3)
* Download seedha `Downloads/EasyDownIt` folder mein save hota hai
* Kisi bhi app se Share -> EasyDownIt karke link bhejo
* yt-dlp roz apne aap update hota hai (footer mein manual "yt-dlp update karo" bhi hai)

## GitHub se APK banane ke steps

1. GitHub par naya repo banao (Private bhi chalega).
2. Is poore folder ko repo mein daalo. **Dhyan:** `.github` ek hidden folder hai, phone ke
   "Upload files" mein aksar nahi dikhta. Do tareeke:
   * **Termux se push (best):** neeche ke commands.
   * **Web se:** repo mein *Add file -> Create new file*, naam likho
     `.github/workflows/build-apk.yml` aur `WORKFLOW-COPY-build-apk.yml` ka poora text paste karo.
3. Repo ke **Actions** tab mein **Build APK** apne aap chalega (ya "Run workflow" dabao). 6-10 minute lagte hain.
4. Run khol ke neeche **Artifacts -> EasyDownIt-APK** download karo, zip kholo.
5. Phone ke liye: `EasyDownIt-arm64-v8a.apk` install karo (zyadatar phones). Na chale to `EasyDownIt-universal.apk`.

Release page chahiye (website par download link ke liye):
`git tag v1.0 && git push --tags` -> Releases mein APK aa jayenge. Us link ko website ke
`static/config.js` mein `APP_URL` mein daal do.

## Termux se push
    pkg install -y git
    cd ~/storage/downloads/easydownit-android      # jaha unzip kiya
    git init && git add -A && git commit -m "EasyDownIt app"
    git branch -M main
    git remote add origin https://github.com/USERNAME/REPO.git
    git push -u origin main
(Password ki jagah GitHub *Personal access token* (repo + workflow permission) lagta hai.)

## Agar build fail ho
Actions mein run kholo -> laal step par click -> aakhri 30-40 lines copy karke bhej do.

## Files
* `app/src/main/assets/web/`  - website UI (yehi UI app ke andar dikhti hai)
* `Engine.kt` yt-dlp logic, `LocalServer.kt` local API, `ServerService.kt` background service,
  `MainActivity.kt` WebView + splash, `Saver.kt` Downloads mein save
# EasyDownIT-app
