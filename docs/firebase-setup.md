# Firebase Authentication Setup

Radr supports optional Firebase Email/Password sign-in, Sign in with Google (via Android Credential Manager), and full offline Guest mode without requiring the proprietary `google-services` Gradle plugin or `google-services.json`. Both the `foss` and `play` flavors authenticate against the Firebase Identity Toolkit REST API using two build-time properties from `local.properties`.

## 1. Create or select a Firebase project

1. Open the [Firebase Console](https://console.firebase.google.com/) and create a project (or open your existing Google Cloud / Firebase project).
2. In the left navigation bar, go to **Build -> Authentication** and click **Get started**.

## 2. Enable sign-in providers

In **Authentication -> Sign-in method**:

1. Enable **Email/Password** (leave Email link optional) and click **Save**.
2. Enable **Google**, set a support email, and click **Save**.
3. Expand the **Web SDK configuration** panel inside the Google provider settings and copy the **Web client ID** (it looks like `<number>-<hash>.apps.googleusercontent.com`). Save this value for `FIREBASE_GOOGLE_WEB_CLIENT_ID`.

## 3. Register the Android app and SHA fingerprints (required for Google Sign-In)

Android Credential Manager checks that the APK signing certificate matches an Android OAuth client in the same Firebase / Google Cloud project.

1. In Firebase Console, go to **Project settings -> General -> Your apps -> Add app -> Android**.
2. Enter the Android package name `com.radr.app`.
3. Get your local debug keystore SHA-1 and SHA-256 fingerprints:

```bash
keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android | grep -E 'SHA1:|SHA256:'
```

4. Paste both `SHA-1` and `SHA-256` into the Android app's **SHA certificate fingerprints** section in Firebase Console. For release builds (Play App Signing or your upload key), add those release fingerprints as well.
5. You do **not** need to commit `google-services.json` to the repository.

## 4. Copy the Firebase Web API Key

1. In Firebase Console, open **Project settings -> General**.
2. Copy the **Web API Key** (starts with `AIza...`). If it is not shown yet, add a Web app or wait a few seconds after enabling Authentication and refresh.

## 5. Configure `local.properties`

Add both values to the git-ignored `local.properties` file in the repository root:

```properties
FIREBASE_WEB_API_KEY=AIzaSy...
FIREBASE_GOOGLE_WEB_CLIENT_ID=1234567890-abcdefg.apps.googleusercontent.com
# Optional: defaults to radr-app.firebaseapp.com for in-app email verification & password reset deep links.
FIREBASE_AUTH_DOMAIN=radr-app.firebaseapp.com
```

For CI or command-line builds, you can instead pass Gradle properties `-PRADR_FIREBASE_WEB_API_KEY=...`, `-PRADR_FIREBASE_GOOGLE_WEB_CLIENT_ID=...`, and `-PRADR_FIREBASE_AUTH_DOMAIN=...`.

## 6. Email verification and in-app password reset

- New email/password accounts automatically receive a Firebase `VERIFY_EMAIL` email and stay blocked from signing in until `emailVerified` is true. Any existing unverified email/password account is also prompted to verify its email on sign-in (with an in-app **Resend email** button).
- Tapping **Forgot password?** runs the reset flow inside Radr (`accounts:sendOobCode` + `accounts:resetPassword`). `MainActivity` registers an `android:autoVerify="true"` intent filter for `https://<FIREBASE_AUTH_DOMAIN>/__/auth/action` and a custom-scheme filter for `radr://auth/action` (for custom continue/redirect handlers), and strictly rejects incoming intents from any other origin. Riders can also paste the email link or `oobCode` directly in the app.
- To skip the Android link chooser dialog automatically (verified Android App Links), host `/.well-known/assetlinks.json` on your Firebase Hosting site (`https://<FIREBASE_AUTH_DOMAIN>/.well-known/assetlinks.json`) with package `com.radr.app` and your debug/release SHA-256 certificate fingerprints.

Rebuild and install the debug APK:

```bash
./gradlew :app:installFossDebug
```

## Troubleshooting

- **Google Sign-In opens and immediately fails (`GetCredentialException` or developer error)**: Confirm the Android app package name in Firebase is `com.radr.app`, that the debug keystore SHA-1/SHA-256 is added in Firebase Project Settings, and that `FIREBASE_GOOGLE_WEB_CLIENT_ID` is the **Web** client ID (not the Android client ID).
- **`No Google account is available on this device`**: On an Android emulator, sign into a Google account in **Settings -> Passwords & accounts** (requires a Google APIs or Google Play emulator image).
- **`This sign-in method is not enabled in Firebase Authentication yet`**: Enable **Email/Password** and/or **Google** in Firebase Console under **Authentication -> Sign-in method**.
- **Guest mode**: Radr always works offline without Firebase configured; tap **Continue as Guest** or **Skip for now** on the welcome screen.
