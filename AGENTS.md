# Android APK updates

- After making app changes, rebuild and sign the main APK in its existing output path with the same application ID and signing identity.
- Whenever the main APK is updated, use ADB to update the existing installation in place on the user's connected AYN Thor and verify the installed version. If the Thor is unavailable, report that the APK was built and the device update is pending.
- Create a separate APK artifact or app installation only when explicitly requested.
