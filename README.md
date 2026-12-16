# CI OMERO for QuPath

[QuPath CI catalog and documentation](https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/)

CI OMERO adds OMERO plates to the CI HCS **Plates** tab and publishes CI Workflow outputs to OMERO. It uses the official QuPath OMERO extension for login, image metadata and raw pixels.

## Use in QuPath

Choose **Extensions → CI OMERO → Connect to OMERO…** to open the official sign-in form. You can also connect or switch servers from the plate browser in **Plates**.

Use **Recent servers** in the CI OMERO menu or the plate browser to reopen the
sign-in form with one of the five last-used server addresses. CI OMERO stores
only the server addresses in the local QuPath profile.

Install QuPath 0.7, the official QuPath OMERO extension with OMERO.java (Ice), CI HCS 0.1.11+, CI Workflow 0.1.11+, CI Analysis 0.5.6+ and CI OMERO. In **Plates**, click **Open OMERO plate…** to browse the server’s screens and plates. Filter by group, owner, name or ID, then select a plate to inspect its details or open it. Browse rows, wells and fields with the same plate controls used for local plates. Field previews and the plate overview share an in-memory cache of rendered OMERO thumbnails. CI OMERO uses Ice for raw image data. The **HCS Plate** step can open a selected OMERO plate directly. Images added to a QuPath project retain their OMERO image and plate links. Reopening remote images requires an active OMERO login.

Add **Send to OMERO** and connect **Results** from one or more **CI Analysis** steps. Select which attachments to send: PNG and SVG plots, CSV tables, or the analysis console as a `.log` file. Set the destination to an OMERO plate or dataset URL. This works with analyses of local project images, images opened via the official OMERO extension and HCS plates.

The step's output folder contains `omero-results.json` with the destination and IDs of files confirmed as attached. The step uses the current official OMERO login. Use matched builds of CI Workflow and CI OMERO for the Results-only step.

Workflows using the earlier **Send Results to OMERO** step for labelled OME-Zarr or ROI export require the matching earlier versions of CI Workflow and CI OMERO.

## Build

Build with JDK 25 and the same QuPath, CI HCS, and official OMERO JARs used at runtime. Provide the directories or files as Gradle properties `qupathAppDir`, `omeroJar`, `omeroIceLibDir`, and `hcsJar`. The CI OMERO JAR contains its own classes and resources.

Compile and run `tools/OmeroSmoke.java` with the built JAR, CI Analysis and
the QuPath dependencies on the classpath. Pass a writable test directory as
the first argument. It checks the plate browser before sign-in, result type
selection, attachment staging and the receipt for a disconnected session.

Recent servers uses the CI server icon in the extension menu and the plate browser. Choose a recent server to open its normal authentication flow.
