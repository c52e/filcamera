# Privacy

The app operates offline and does not request INTERNET or location permission. No
analytics or account SDK is included. Camera permission is used for capture; system
file pickers grant access to imported/exported DNGs. Sharing grants temporary read
access to the selected file through FileProvider. App backup is disabled.

Original DNGs, developed JPGs and metadata live in app-private storage. By default,
captures and darkroom copies also save a JPG to `Pictures/FILCamera`. Turning off
automatic gallery saving in Settings keeps new versions in the app. You can still
save individual or selected photos to the system gallery manually.
Exports and shares leave the app sandbox at the user's request. Batch export
copies the selected originals, including embedded metadata, to the folder
you choose. A cloud storage provider may sync that folder.
System gallery copies remain after deleting an in-app photo.
Uninstalling removes private photos. Export any photos you want to keep first.

FILCamera processes photos and their metadata on your device. Newly generated JPGs
may contain EXIF information such as capture date and time, time zone offset,
camera make and model, exposure settings, and focal length. When you share a JPG,
recipients can read this information.

Local problem reports retain bounded recent actions, error snapshots and device/app
versions in private, non-backed-up storage. Photos, location and document contents
are not collected. Paths and URIs in diagnostic text are redacted. Users can review,
copy or explicitly share reports from Settings → Problem diagnosis; no report is
uploaded automatically. See [diagnostics.md](diagnostics.md) for retention limits.
