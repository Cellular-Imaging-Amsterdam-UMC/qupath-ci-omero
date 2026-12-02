---
name: qupath-ci-omero
description: Select OMERO HCS plates and configure CI Workflow result publishing to OMERO.
---

Use the official QuPath OMERO extension for the authenticated connection. HCS Plate accepts an OMERO plate URL in `platePath` when CI OMERO is installed, for example `https://server/webclient/?show=plate-123`. Confirm the actual server, plate ID and well selection. A normal Project images source can route both local images and images opened through the official OMERO extension.

`OMERO_RESULTS` (Send Results to OMERO) accepts `RESULTS` from CI Analysis for PNG/SVG plots, CSV and console logs. Route `IMAGES` or `OBJECTS` for OME-Zarr and optional ROIs. This is a terminal step. Confirm the user's destination and file types because a run writes to OMERO.

- `target` is the plate or dataset URL for attachments. `plots`, `tables` and `logs` default to true.
- `zarr` defaults to false. When enabled, `dataset` names the OMERO dataset URL, `shared` is its existing local BIOMERO shared folder and `relative` is the same folder relative to the BIOMERO data root. `annotations` and `detections` default to true and select instance label layers. A queued import appears separately in the receipt.
- `rois` defaults to false. Each routed image needs its original OMERO image identity. For a single local image, `roiImage` can explicitly identify its matching OMERO image in the same orientation and coordinate system. Never infer this identity from a filename.

Use `workflow_context` and `workflow_validate` to check availability and port types. Preserve the active workflow’s run rules. CI OMERO reuses the active login and settings must never contain a password or session token.
