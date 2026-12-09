HAL-FORMS fixtures recorded on 2026-12-02 from the running demo services
(`Accept: application/prs.hal-forms+json`), pretty-printed with `python3 -m json.tool`
(which also normalises numbers, e.g. `5.00` becomes `5.0`). Form defaults are random per request.

- `wagering-index.json`: `GET http://localhost:8092/` (re-recorded on 2026-12-09)
- `wallet-index.json`: `GET http://localhost:8091/`
- `customer-collection.json`: `GET http://localhost:8090/api/customer?size=2`
- `placement-form.json`: `GET http://localhost:8092/api/placement`
