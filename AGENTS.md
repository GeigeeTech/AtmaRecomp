# Android APK updates

- After making app changes, rebuild and sign the main APK in its existing output path with the same application ID and signing identity.
- Whenever the main APK is updated, use ADB to update the existing installation in place on the user's connected AYN Thor and verify the installed version. If the Thor is unavailable, report that the APK was built and the device update is pending.
- Create a separate APK artifact or app installation only when explicitly requested.

# Commits and pushes

- When the requested changes are working and verification has passed, summarize the results and ask whether to commit and push the changes. Wait for the user's approval unless they already requested a commit and push for those changes.
