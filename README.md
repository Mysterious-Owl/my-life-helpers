# My Life Helpers

A suite of lightweight, frontend-only web applications powered by Firebase.

## First App: Cards & People

A simple tool to track credit card bills and personal debts. 
- Add debts with a title, category, due date, amount, and remarks.
- See what each person owes, open a person to see the single deals, settle them all or record a part payment.
- View total debt amount grouped by category.
- Built without any heavy frontend frameworks (Vanilla JS, HTML, CSS).
- Only accessible by users created in the Firebase console.

## Second App: Calendar & Logging

Switch on ready-made series (water, walk, coffee...) or create your own in Settings, log them with one tap on `/calendar`, and tap any day to see what happened. **This week** (`/week`) shows which goals you met and what is left today.

**On your phone:** open the site in Chrome, then menu -> "Add to Home screen" -> Install. Long-press the app icon and drag **Log Water** onto the home screen: each tap logs the first one-tap amount of the series named "Water". `/calendar?add=<series name in lowercase, spaces as dashes>` does the same for any series.

**Offline:** after the first online visit the app opens without internet. Logs are saved on the device and sync when the app is next open with a connection. Finance still needs internet.

**Android app:** `android/` (Android 12+) shows the website's own screens and adds what a website cannot do: a single series widget, an 8-button widget, widgets for card bills and to-dos (with previews in Settings, 2.7 or later), bill notifications and the bill alarm. Website changes reach it without a new install. Download it from the [latest release](https://github.com/Mysterious-Owl/my-life-helpers/releases/latest), or build it with `cd android && ./gradlew assembleRelease` (needs the Android SDK and JDK 17+); the APK is in `app/build/outputs/apk/release/`. It is signed with the debug key of the computer that builds it, so build updates on the same computer. Your own build does not install over a downloaded one.

**To-do:** `/tasks` has one or more lists, with details, a date and a star for each to-do, and a Completed section. The to-do widget shows all lists or one; tap its title to choose. It works offline like the logs. The order is set in `public/tasks.js` and mirrored in `android/.../WidgetRows.kt`; change both together. To-dos live under `users/{uid}/tasks`, lists under `users/{uid}/taskLists`.

**My apps:** Settings, then My apps opens your other apps and websites. Android apps open only from the Android app (2.3 or later). A card can also have a bank app, which its unpaid bills then open.

**Card bills:** each card has a bill day and a due day. A bill can be paid until the due date plus the grace days in Settings (3 by default). The rules are in `public/bills.js` and mirrored in `android/.../Bills.kt`; change both together. The Android app reminds you 2 days before the due date, on the day, and each morning a bill is late, with or without an amount.

**Part payments:** an open deal's `amount` is what is still left. Each part payment is a settled deal with `partOf` set to the open one (see `public/deals.js`).

**Tests:** `node --test tests/*.mjs` for the website, `./gradlew testReleaseUnitTest` in `android/` for the app.

Logs live under `users/{uid}/logs` and are covered by the existing database rules.

## Setup Instructions

1. **Firebase Project Setup**:
   - Create a project in the [Firebase Console](https://console.firebase.google.com/).
   - Enable **Authentication** and choose **Email/Password** as the sign-in method.
   - Enable **Realtime Database** and set the rules from `database.rules.json`.
   - In Project Settings, find your Web App configuration (API Key, Auth Domain, etc.).
2. **Configure App**:
   - Open `public/app.js` and replace the `firebaseConfig` object placeholder with your actual Firebase config.
3. **Running Locally**:
   - You can serve the `public/` directory using any local web server (like `npx serve public`).
4. **Deployment**:
   - Install Firebase CLI: `npm install -g firebase-tools`
   - Login to Firebase: `firebase login`
   - Initialize project (if not already done): `firebase init hosting`
   - Deploy: `firebase deploy --only hosting`

## User Management
As per the requirements, registration is disabled in the frontend. To add a user:
1. Go to Firebase Console -> Authentication -> Users tab.
2. Click "Add User" and enter an email and password.
3. The user can now use those credentials to log into the app.
