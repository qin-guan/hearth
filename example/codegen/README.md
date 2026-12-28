# Fixture for the example's generated code

`states.json` and `services.json` are a small, made-up Home Assistant instance in the
shape of `GET /api/states` and `GET /api/services`. The files in
`../src/com/example/home/` are generated from them and must not be edited. After changing
the fixture or the generator, run from the project root:

```sh
./kotlin run -m hearth-codegen -- \
  --states-file example/codegen/states.json \
  --services-file example/codegen/services.json \
  --package com.example.home \
  --output example/src
```

`hearth-codegen`'s tests fail while the checked-in files differ from the generator's output.

To generate from your own instance instead, pass `--url` and `--token env:HA_TOKEN`.
Do not commit dumps of a real instance: states can hold locations and other private data.
