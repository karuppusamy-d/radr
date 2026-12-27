# RideHud Apex

[The Apex master](../branding/apex.svg) uses an aqua-to-indigo navigation arrow and a white trail on midnight blue. [The Google Play export](../branding/google-play.png) is a full square 512 x 512 sRGB RGBA PNG. Google Play applies the corner mask and shadow per its [icon specifications](https://developer.android.com/distribute/google-play/resources/icon-design-specifications). The [trademark policy](../TRADEMARK.md) applies to these assets.

## Android and Wear OS

Both modules include [the shared Android resources](../branding/res) in their main source set. The adaptive launcher uses the 72-unit mark inside a 108-unit canvas. The themed icon uses the same silhouette. The phone keeps density-specific square and round WebP fallbacks for Android 7.1. Wear OS starts at API 30 and uses the adaptive icon directly.

Both activities use AndroidX SplashScreen with the transparent Apex mark centered on black. On Android 12 and later, [the animated vector](../branding/res/drawable-v31/splash_icon.xml) glides upward by four viewport units as the white trail fades from 20% to full opacity. The 72-unit mark stays within the system mask on a 120-unit canvas. The animation plays once over 320 ms. Android can dismiss it as soon as the app is ready. Android 11 and earlier use the static mark in each module's drawable/splash_icon.xml.

The phone Settings footer and the interactive watch ready screen reuse the mark. The watch leaves room for the notification permission prompt and omits the mark in ambient mode. Notifications and the watch ongoing activity use the white ic_ridehud_status silhouette. Active HUD colors, maneuver arrows and map markers follow the rider's settings.

## Updating the artwork

The splash and static logo share the paths in [apex.xml](../branding/res/values/apex.xml) and the gradient in [apex_ice.xml](../branding/res/color/apex_ice.xml). Keep the paths aligned with apex.svg and ic_ridehud_status.xml. The SVG gradient uses object bounding box coordinates and the Android gradient uses viewport coordinates. Regenerate the Play PNG and the phone mipmaps after changing the master. Check the launcher with round and themed masks, cold start each app, and verify the watch idle layout with notifications both enabled and disabled.
