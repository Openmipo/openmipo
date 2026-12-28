# OpenMipo Community Report Packs (`report-packs/`)

Decoupled, pure-frontend **Apache ECharts** report plugins that render printable 1–2 page A4 doctor-visit summaries directly inside a local browser from an exported [`OpenActivitySchema v1`](../contracts/open_activity_schema_v1.json) JSON file — zero server upload, zero dynamic code loaded into the Android APK.

Used both inside the local `:8080` LAN Web Admin ([`../web-admin/`](../web-admin/)) and in the public zero-upload static viewer (`openmipo.com/viewer/`, built from the companion `openmipo-web` repository).

## Planned Structure (Phase 1.5)
```text
report-packs/
├── registry.json
├── general-90d-wellness/
│   ├── manifest.json
│   ├── report.js
│   └── prompt.txt
├── dementia-sundowning-90d/
└── post-op-mobility-12w/
```

Contributions from clinicians, physical therapists, caregivers, and open-source developers are welcome via Pull Request. All reports must consume fields strictly defined in [`../contracts/open_activity_schema_v1.json`](../contracts/open_activity_schema_v1.json) and retain clear non-medical disclaimers.
