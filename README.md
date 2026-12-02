# CI OMERO for QuPath

CI OMERO adds OMERO plates to the CI HCS **Plates** tab and publishes CI Workflow outputs to OMERO. It uses the official QuPath OMERO extension for login, image metadata and raw pixels.

## Use in QuPath

Install QuPath 0.7, the official QuPath OMERO extension with OMERO.java (Ice), CI HCS 0.1.11+, CI Workflow 0.1.8+, CI Analysis and CI OMERO. Connect from the OMERO menu. In **Plates**, click **Open OMERO plate…** to select a server and plate. Browse rows, wells and fields with the same plate controls used for local plates. The **HCS Plate** step can open a selected OMERO plate directly. Images added to a QuPath project retain their OMERO image and plate links. Reopening remote images requires an active OMERO login.

Add **Send Results to OMERO** and connect the ports for the selected output types:

| Port | Outputs |
| --- | --- |
| **Results** from CI Analysis | PNG and SVG plots, CSV tables and the script console as `.log`. The configured OMERO plate or dataset receives the files as attachments. |
| **Images** or **Annotations & detections** | Derived OME-Zarr images, with optional annotation and detection instance labels, or ROIs. Ordinary project images and images opened through the official OMERO extension both work. |

For native OME-Zarr registration, choose a destination OMERO dataset and an existing folder shared with BIOMERO. Enter the matching folder relative to BIOMERO’s data root. For example, when a workstation sees `D:\biomero-share\results` and BIOMERO sees `/data/results`, enter `results`. The workflow copies each complete store and submits it to the BIOMERO importer. Keep that folder available to the importer. The run receipt distinguishes queue submission from registration by the importer.

Enable ROIs to send saved QuPath annotations and detections to their source OMERO images. For one local image, you can supply the corresponding OMERO image URL if its coordinate system matches. The step checks image dimensions and Z/T planes. Leave ROIs unchecked for local images without a matching OMERO image. Any mask output remains in the exported OME-Zarr.

The workflow’s output folder contains `omero-results.json` with uploaded file annotation IDs, ROI counts, and submitted store paths. Workflow settings contain object URLs and output selections. Authentication is obtained from the current official OMERO connection.

## Build

Build with JDK 25 and the same QuPath, CI HCS, and official OMERO JARs used at runtime. Provide the directories or files as Gradle properties `qupathAppDir`, `omeroJar`, `omeroIceLibDir`, and `hcsJar`. The CI OMERO JAR contains its own classes and resources.
