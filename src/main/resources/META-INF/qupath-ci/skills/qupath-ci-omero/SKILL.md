---
name: qupath-ci-omero
description: Select OMERO HCS plates and configure CI Workflow result publishing to OMERO.
---

Use the official QuPath OMERO extension for the authenticated connection. HCS Plate accepts an OMERO plate URL in `platePath` when CI OMERO is installed, for example `https://server/webclient/?show=plate-123`. Confirm the actual server, plate ID and well selection. A normal Project images source can route both local images and images opened through the official OMERO extension.

`OMERO_RESULTS` (Send to OMERO) is a terminal step with one `RESULTS` input. Connect it to `ANALYSIS` steps. It attaches selected analysis plots (PNG/SVG), CSV tables and console logs to an OMERO plate or dataset. Confirm the user's destination and file types because a run writes to OMERO.

Set `target` to the plate or dataset URL. The boolean settings `plots`, `tables` and `logs` all default to true. Use at least one of these file types. Check `omero-results.json` for the confirmed attachment IDs.

Use `workflow_context` and `workflow_validate` to check availability and port types. Preserve the active workflow’s run rules. CI OMERO reuses the active login and settings must never contain a password or session token.

## Reference

https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/extensions.html#omero

- OMERO_RESULTS (RESULTS → sink) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-omero-results
