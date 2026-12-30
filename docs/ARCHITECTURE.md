# Architecture

`CameraActivity` presents Compose camera, library, photo viewer and darkroom pages.
`CameraViewModel` exposes state. `CameraCoordinator` owns Camera2 preview/capture
coordination, and `EditSession` owns cancellable editing. `PhotoRepository` indexes
private DNG/JPG/JSON records and publishes encoded copies to MediaStore.

One `FilmWorker` serializes Vulkan LUT, RAW and film work. Native contexts and image
handles belong to it. Cancellation occurs at safe submitted-work boundaries.

Capture: Camera2 RAW → full calibration/demosaic → framing, ProPhoto and orientation
→ film exposure/spatial effects/development → print/paper → scanner/output → RGBA8
readback → JPG 95. Intermediate floating-point images remain GPU-resident. A cropped
input still spans a simulated 36 mm long-edge film frame.

GPU frames use optimal-tiling R32F array images. RAW stores CFA and green in
two layers of one image and RGB in three layers per image. The film engine
borrows the prepared input by ID, meters it on the GPU and alternates writable
images for spatial effects. Halation reuses the destination for its last sweep.
Grain reads nine density layers in R16F when supported and R32F otherwise.
Completed R32F surfaces return to a worker-local pool limited to three idle
images and 256 MiB. Only exact dimensions and layer counts can be reused.
New images transition to GENERAL in the next serialized worker submission.
A failed submission leaves the transition pending. The shared native budget
charges actual image allocation sizes until destruction, including idle images.
Nine-layer density images stay outside that pool. Automatic format selection
checks array layers, extent and resource size before building the film cache key.
Allocation failures propagate without retrying at higher precision.

Uploads, small statistics and tables, FFT workspaces and the final packed RGBA8
output still use buffers. Their descriptor ranges must fit the device limit.
The explicit host RGB API for DNG thumbnails, LUT baking and numerical checks
copies layers through transfer memory and interleaves them on the CPU.

RAW calibration now includes GPU opposed-channel highlight reconstruction before
lens shading and demosaic. It uses sensor-white saturation masks and nearby valid
samples to estimate clipped colors; original DNG data are unchanged. The prepared
linear input remains cached by `EditInput`, so recipe edits do not rerun this stage.
This does not change the Camera2 ISP/GLES viewfinder path.

Darkroom previews retain one GPU float32 CMY negative after film development,
including fixed-seed grain. The cache uses the immutable GPU input image ID,
dimensions, film profile/exposure/development, spatial policy, film diffusion,
grain and halation strengths, grain seed and numerical execution settings.
Paper profile, print exposure/compensation, contrast, filters and print diffusion
reuse it and rerun printing plus scanning.
Film-side edits replace it. A device copy restores the negative into writable
scratch before printing, so spatial ping-pong cannot mutate the cached plane.
No intermediate image crosses to the CPU. The 3 MP preview adds at most 36 MB
of pixel storage (plus device alignment); cache admission failure continues
with a complete render. LUT baking, capture and final saving disable and release
the cache. Closing/cancelling/failing a native render also discards it.

Preview: Camera2 ISP → GLES, framing/metering and a device-generated recipe LUT.
LUT updates do not restart the camera. The existing table remains until a validated
replacement is uploaded; without one, the view uses ISP output.

The original DNG, frozen recipe/seed/framing/white-balance metadata and final image
are the persistent truth. Darkroom renders a smaller temporary preview; Save copy
recomputes the final resolution and stores a separate version in the app. Capture
and Save copy read the same gallery preference when requested. Manual gallery
saves bypass this preference. Deleting a photo in the app leaves gallery copies intact.

`strings` owns Android localization. Its application-context resources follow the
system locale on UI and worker threads. English is the fallback; Simplified Chinese
(`zh-Hans`), Traditional Chinese (`zh-Hant`) and Japanese (`ja`) have complete
resources, including diagnostic UI. Android 13+ system app-language settings use
`locales_config.xml`; there is no in-app language selector. Enum display labels resolve on access;
recipe keys, stages, file formats and capture identifiers are not translated.
Low-level native and numerical diagnostic text remains English.
