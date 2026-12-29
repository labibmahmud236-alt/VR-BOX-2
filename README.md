# VR Box Player

ফোন VR বক্সে (Cardboard ধরনের) ঢুকিয়ে **হাতের ইশারায়** চালানোর Android অ্যাপ।
স্ক্রিন ছোঁয়ার দরকার নেই — পেছনের ক্যামেরা হাত দেখে, আপনি 360° দৃশ্যের ভেতরে
বসে ভাসমান বড় স্ক্রিনে লোকাল ভিডিও, YouTube আর ওয়েব ব্রাউজ করেন।

> ⚠️ **আপনার VR বক্সে পেছনের (rear) ক্যামেরার সামনে খোলা জায়গা থাকতে হবে।**
> নাহলে হাত দেখা যাবে না। তখন gaze cursor দিয়ে চালাতে হবে (বোতামের দিকে
> ২ সেকেন্ড তাকিয়ে থাকুন)।

## হাতের ইশারা (Hand gestures)

| ইশারা | কাজ |
|---|---|
| তর্জনীর ডগা নাড়ানো | Cursor নড়ে (smoothing + calibration সহ) |
| বুড়ো আঙুল + তর্জনী pinch | Click |
| Pinch ধরে টানা | Scroll / drag (ভিডিও স্ক্রিনে টানলে screen আকার/উচ্চতা) |
| খোলা হাত ১ সেকেন্ড | Menu / control bar দেখান-লুকান |
| বামে / ডানে swipe | Back / Forward (ভিডিওতে ∓৩০ সেকেন্ড seek) |
| "V" চিহ্ন ১ সেকেন্ড | View recenter |
| হাত না পেলে | Gaze cursor — বোতামে ২ সেকেন্ড তাকালে click; উপরে amber dot = হাত দেখা যাচ্ছে না |

প্রতিটি click/gesture-এ শব্দ + vibration feedback আছে। বোতামগুলো বড় করে বানানো।

## ফিচার

**লোকাল ভিডিও** — সব ফোল্ডার (Downloads সহ), thumbnail, নাম, duration,
sort (নাম/তারিখ/দৈর্ঘ্য/আকার), search; play/pause/seek/volume/next/previous,
subtitle track বেছে নেওয়া (embedded + পাশে থাকা `.srt`/`.vtt` auto-load),
resume position, speed; screen আকার/দূরত্ব/বাঁক (curve); মোড: 2D, 3D
side-by-side, 180°, 180° 3D, 360°, 360° 3D; বড় in-VR confirm dialog দিয়ে
delete। সব permission 2D setup স্ক্রিনে একবার নেওয়া হয় — VR-এর ভেতরে
system dialog আসে না (all-files access দিলে)।

**YouTube** — Home থেকে YouTube ওয়েবসাইট GeckoView-তে খোলে; search, browse,
play, VR স্ক্রিনে fullscreen। ভিডিও download করা হয় না, YouTube-এর শর্ত
ভাঙা হয় না। **Google sign-in:** embedded GeckoView-তে Google মাঝে মাঝে
"browser not secure" বলে sign-in আটকে দেয় — এটা ডিভাইসে test না করে
নিশ্চিত বলা যায় না, user-agent spoof করে এড়ানো হয়নি।

**ব্রাউজার (Mozilla GeckoView, WebView নয়)** — tabs, address bar,
back/forward/reload, bookmarks, history; **Extensions manager**: Firefox-
compatible WebExtension install (addons.mozilla.org-এর signed `.xpi` URL বা
সাজেস্ট করা তালিকা থেকে), enable/disable/remove; in-VR keyboard (বাংলা +
English) ও voice input (বাংলা/English)। ওয়েবপেজের text field-এ focus গেলে
keyboard নিজে থেকে খোলে।

**360° Scene (১২টি)** — সমুদ্র সৈকত, মেঘলা আকাশ, বরফের শহর, ছাদের ওপর,
নদীর ধার, পাহাড়ের চূড়া, বন, রাতের শহর, তারাভরা আকাশ, মরুভূমিতে সূর্যাস্ত,
হ্রদ, সিনেমা হল। সবই **আসল** equirectangular panorama, 4096×2048, Poly Haven
CC0 — কোনোটাই generate/draw করা নয়, flat ছবি stretch করা নয়। Preview
thumbnail সহ VR-এর ভেতর থেকেই বদলানো যায়, scene dim করা যায়।
সূত্র/license: [CREDITS.md](CREDITS.md) ও [docs/scene-credits.md](docs/scene-credits.md)।
("Above the clouds"-এর সত্যিকারের 360° ছবি compatible license-এ পাওয়া যায়নি —
বদলে pure-sky মেঘলা আকাশ দেওয়া হয়েছে, নামও সেভাবেই লেখা।)

**সেটিংস** — lens distortion, চোখের দূরত্ব (IPD), screen আকার/দূরত্ব/বাঁক,
brightness, scene dim, hand sensitivity, বাম/ডান হাত, camera fps,
gaze cursor on/off, hand calibration (চার ধার)।

**Performance** — stereo render target 60 fps; hand tracking background
thread-এ ১৫–৩০ fps (settings অনুযায়ী); ফোন গরম হলে (thermal status)
render scale ও hand fps নিজে থেকে কমে।

## v1.1.0 — Customize, dual screen, mouse

- **Head tracking fix:** v1.0.x-এর rotation conversion ভুল ছিল (world উল্টাপাল্টা
  ঘুরত)। সঠিক landscape conversion + VR খুললেই auto-recenter।
- **Mouse-arrow cursor:** হাত ক্যামেরার সামনে এলেই বড় সাদা arrow cursor দেখা যায়,
  pinch-এ সবুজ হয়। যেকোনো হাতই চলবে (settings-এ বাম/ডান বেছে নেওয়া যায়)।
- **Bluetooth mouse:** pair করা থাকলে VR-এর ভেতরে mouse দিয়ে cursor, click,
  drag, wheel scroll; right click = back, middle click = recenter।
- **Dual screen:** পাশে দ্বিতীয় ভাসমান screen (ভিডিওর পাশে ব্রাউজার / ব্রাউজারের
  পাশে ভিডিও / menu)। বামে-ডানে বসানো, আকার বদলানো যায়।
- **Screen নিজের মতো:** Home/bar থেকে বড়-ছোট, scene আগের/পরের; screen-এর
  উপরের ধার ধরে টেনে সরানো, নিচের-ডান কোণ টেনে আকার বদল — সব save থাকে।

## In-app update

অ্যাপ খুললেই GitHub Releases-এ নতুন version আছে কিনা নিজে থেকে check করে;
থাকলে update window আসে, এক click-এ download (progress সহ) হয়ে system
installer খোলে — বারবার GitHub থেকে manually download করতে হয় না।
2D setup স্ক্রিনে "Update আছে কিনা দেখুন" বোতামও আছে। প্রথমবার Android
"install unknown apps" অনুমতি চাইবে — এটা Android-এর নিরাপত্তা নিয়ম।

## প্রযুক্তি / Architecture

- Kotlin, native Android, minSdk 26, targetSdk/compileSdk 34, landscape immersive
- VR: OpenGL ES 2.0 side-by-side stereo, Cardboard polynomial barrel-distortion
  shader (k1/k2 adjustable), rotation-vector (gyro fusion) head tracking,
  IPD offset। *নোট:* Google Cardboard SDK-এর কোনো Maven artifact নেই
  (source-only C++ SDK, NDK/JNI লাগে) — তাই একই distortion model shader-এ
  implement করা হয়েছে। বিস্তারিত: [docs/api-research.md](docs/api-research.md)
- ভিডিও: Media3 ExoPlayer → SurfaceTexture → VR স্ক্রিনের texture
- ব্রাউজার: GeckoView → `GeckoDisplay` Surface → একই স্ক্রিন texture;
  pinch/drag touch event হিসেবে forward হয়
- হাত: MediaPipe Hand Landmarker (on-device) + CameraX rear camera analysis

মডিউল: `gl/` (renderer, shaders), `head/`, `hand/`, `media/` (library+player),
`browser/`, `ui/` (canvas VR UI + keyboard), `settings/`।

## Build

দরকার: JDK 17, Android SDK platform 34 + build-tools 34।

```bash
git clone https://github.com/labibmahmud236-alt/VR-BOX-2.git
cd VR-BOX-2
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleDebug        # অথবা assembleRelease
```

APK পাবেন `app/build/outputs/apk/debug/`-এ, ABI অনুযায়ী আলাদা
(`app-arm64-v8a-debug.apk` বেশিরভাগ ফোনের জন্য)। GeckoView engine-এর কারণে
APK বড় (~১৫০ MB+) — এটা স্বাভাবিক।

Release build unsigned; নিজের keystore দিয়ে sign করে নিন, অথবা GitHub
Release-এর debug-signed APK সরাসরি install করুন (sideload)।

## সৎ অবস্থা (Honest status)

এই সংস্করণটি compile-verified, কিন্তু **আসল ফোনে VR বক্সে test করা হয়নি** —
নিচের জিনিসগুলো ডিভাইসে যাচাই বাকি: head-tracking দিক/স্থিরতা, distortion
আপনার lens-এর সাথে মিল, হাতের gesture threshold (pinch/palm/swipe),
GeckoView surface recovery, বাংলা keyboard commit, Google sign-in,
extension compatibility, আর আসল fps/গরম হওয়া। সমস্যা পেলে settings থেকে
distortion/IPD/sensitivity/calibration ঠিক করে দেখুন প্রথমে।
