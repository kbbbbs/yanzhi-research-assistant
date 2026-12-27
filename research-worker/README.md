# Research chart worker

Install dependencies with `python -m pip install -r requirements.txt`.
Run `python chart_worker.py data.csv spec.json output-directory`.
The JSON specification accepts `kind`, `x`, `y`, `title`, `xLabel`, `yLabel`.
Supported kinds are `table`, `line`, `bar`, `radar`, `radar3d`.
`x` and `y` are original CSV column names. Units in those names remain visible.

The worker executes fixed templates. Additional fields cannot introduce executable code.
UTF-8 CSV is limited to 20 MiB, 100000 rows and 100 columns. Duplicate headers are rejected.
Missing values produce line gaps and absent bars. Radar requires complete non-negative values.
Non-line plots support at most 100 rows. Explicitly filter larger inputs first.

Every result contains PNG, SVG, PDF, deterministic numeric summaries, the source CSV,
the chart specification, and a standalone reproduction script.
Run `python reproduce.py data.csv spec.json reproduced --no-bundle` inside a downloaded bundle.
