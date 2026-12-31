# <img src="public/icon-192.png" width="40" alt=""> Opu

Card bills, a to-do list, money between people, and a calendar for daily habits, in one small app. It is a website you can install, plus an Android app that adds widgets, reminders and an alarm.

- **No framework, no build step:** plain JavaScript, HTML and CSS on Firebase.
- **Opens at once and offline:** habits and to-dos can be added without internet and are sent later.
- **Private:** only people you add in the Firebase console can log in, and each sees only their own data.

The app was called My Life Helpers before version 2.9, and some technical names still are.

## What it does

| Page | |
|---|---|
| **Home** | What has to be paid or done next, and one-tap buttons to log something |
| **Calendar** | What was logged on each day. **This week** shows which goals were met and what is left today |
| **To-do** | One or more lists, with details, a date and a star for each to-do |
| **Cards** | Credit card bills by due date, with grace days. A tick marks a bill as paid and adds it to the calendar |
| **People** | Who owes whom, with part payments and one tap to settle all |
| **Settings** | Things to log, cards, people, reminders, widgets, and links to your other apps |

**Things to log** can be ready-made (water, walk, coffee...) or your own, with a unit, a daily goal and one-tap amounts.

**Without internet** the bills, deals and settings show the last known state but cannot be changed, so nothing is paid twice.

## Install

**Website:** open it in Chrome, then menu, **Add to Home screen**, **Install**. Long-press the icon and drag **Log Water** out for a button that logs the first amount of "Water". `/calendar?add=<name in lowercase, dashes for spaces>` does the same for anything else you log.

**Android 12 or later:** download the app from the [latest release](https://github.com/Mysterious-Owl/my-life-helpers/releases/latest). It finds later versions by itself under **App update** in Settings. It adds:

- widgets for card bills, to-dos, up to eight log buttons, and a single thing to log
- a notification 2 days before a bill is due, on the day, and each morning it is late
- an alarm on the last grace day, at 18:00 unless you change it

## How it is built

The Android app shows the website, so a change to `public/` reaches it without a new version. Only the widgets, reminders and updates are Kotlin.

| File in `public/` | |
|---|---|
| `app.js` | Login, pages, Home, cards, people and settings |
| `logs.js`, `week.js` | Calendar, things to log, and the weekly view |
| `todo.js`, `tasks.js` | To-do screen, and its rules |
| `bills.js`, `deals.js` | Rules for bill dates, and for money between people |
| `apps.js` | My apps, and the bank apps of cards |
| `ui.js` | What the screens share: elements, messages, amounts and dates |
| `log-store.js` | The copy on the device, and changes that wait to be sent |
| `sw.js` | Opens the app offline |

- **New files:** add a new file to `SHELL` in `sw.js`, or it will be missing offline. Change `CACHE` there with every release. Users get a new version on the second start.
- **Rules that exist twice:** the widgets need some rules in Kotlin too. Change both together:
  - bill dates: `public/bills.js` and `android/.../Bills.kt`
  - to-do order and lists: `public/tasks.js` and `android/.../WidgetRows.kt`
- **Fresh widgets:** `LiveService.kt` listens to the database while the phone is unlocked, so changes from the website or another device show at once. `SyncJob.kt` is the fallback, about every 30 minutes. Neither looks for changes while the phone is locked. Android shows a silent notification for the service, which can be hidden.
- **Part payments:** the `amount` of an open deal is what is still left. Each part payment is a settled deal with `partOf` set to the open one.

Everything is stored in the Realtime Database under `users/{uid}`:

| Path | |
|---|---|
| `config` | Cards, people, reminders, log buttons and My apps |
| `transactions` | `creditCards` (bills) and `personalDeals` |
| `logs` | `series` (things to log) and `entries` by day |
| `tasks`, `taskLists` | To-dos and their lists |

## Set up your own

1. Create a project in the [Firebase console](https://console.firebase.google.com/). Turn on **Authentication** with **Email/Password**, and **Realtime Database** with the rules from `database.rules.json`, which keep each user's data private.
2. Put your web app's configuration in `firebaseConfig` in `public/app.js`, and the same key and addresses in `android/app/build.gradle.kts`.
3. Put your project's ID in `.firebaserc`, then deploy the website:
   ```
   npm install -g firebase-tools
   firebase login
   firebase deploy --only hosting
   ```
4. Add each user in the Firebase console under Authentication, **Users**, **Add user**. There is no sign-up page.

To try the website on your computer, run `firebase serve --only hosting`. It uses the live database. In this repository, every push to `master` deploys the website.

**Android app:** `cd android && ./gradlew assembleRelease` (needs the Android SDK and JDK 17 or later). The APK is in `app/build/outputs/apk/release/`. It is signed with the debug key of your computer, so build updates on the same one. It does not install over a downloaded version. **App update** looks at this repository's releases; change `LATEST` in `Updates.kt` for your own.

## Tests

```
node --test tests/*.mjs                      # website
cd android && ./gradlew testReleaseUnitTest  # Android app
```
