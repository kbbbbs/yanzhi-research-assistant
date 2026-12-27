export const emptyOrigin = () => ({
  enabled: false,
  versionId: "",
  parseRevision: null,
  tableNumber: "",
  page: 1,
  dataset: "",
  split: "",
  model: "",
  filters: "",
  confirmed: false,
});
export function sourceFromEvidence(evidence, papers) {
  const a = evidence?.anchor,
    cell = a?.cell,
    conditions = evidence?.conditions || {};
  const paper = papers.find((p) => p.id === a?.versionId && !p.archived);
  if (!paper || !cell || paper.parseRevision !== a.parseRev)
    throw new Error("原件不存在或解析修订已变化，请重新定位表格。");
  return {
    ...emptyOrigin(),
    enabled: true,
    versionId: paper.id,
    parseRevision: a.parseRev,
    page: a.page || 1,
    tableNumber: String(
      cell.table || cell.tableId || conditions.tableNumber || "",
    ).replace(/^(Table|表)\s*/i, ""),
    dataset: conditions.dataset || "",
    split: conditions.split || "",
    model: conditions.model || paper.title || "",
    filters: cell.configuration || conditions.configuration || "",
  };
}
export function buildChartSource(origin, papers, spec) {
  if (!origin.enabled) return undefined;
  const paper = papers.find((p) => p.id === origin.versionId && !p.archived);
  if (
    !paper ||
    !paper.parseRevision ||
    paper.parseRevision !== origin.parseRevision
  )
    throw new Error("原件不存在或解析修订已变化，请重新选择来源。");
  if (!origin.confirmed) throw new Error("请逐点核对原表并确认。");
  if (!Number.isInteger(origin.page) || origin.page < 1)
    throw new Error("请填写有效页码。");
  if (!spec.x || spec.y?.length !== 1 || !spec.yUnit?.trim())
    throw new Error("核对原表需要一列横轴、一列指标及纵轴单位。");
  const result = {
    versionId: paper.id,
    parseRevision: paper.parseRevision,
    page: origin.page,
    unit: spec.yUnit.trim(),
    xColumn: spec.x,
    yColumn: spec.y[0],
    confirmed: true,
  };
  for (const key of ["tableNumber", "dataset", "model", "filters", "split"]) {
    const value = String(origin[key] || "").trim();
    if (!value || value.length > 300)
      throw new Error(
        "请填写表号、数据集、划分、模型和筛选条件，每项最多 300 字。",
      );
    result[key] = value;
  }
  return result;
}
export function chartKey(fileRef, spec, source) {
  return JSON.stringify([
    fileRef,
    spec.kind,
    spec.x,
    spec.y,
    spec.title || "",
    spec.xUnit || "",
    spec.yUnit || "",
    source || null,
  ]);
}
export function verifiedChart(artifact) {
  const data = artifact?.data;
  return (
    artifact?.type?.toLowerCase() === "chart" &&
    artifact.verificationStatus === "VERIFIED" &&
    artifact.adoptable === true &&
    data?.verificationStatus === "VERIFIED" &&
    data.adoptable === true &&
    !!artifact.id &&
    !!artifact.revision &&
    !!artifact.imageFileRef &&
    !!artifact.content &&
    data.caption === artifact.content &&
    !!data.source?.versionId &&
    !artifact.readOnly &&
    Number.isInteger(data.source.page) && data.source.page > 0 &&
    Number.isInteger(data.source.parseRevision) && data.source.parseRevision > 0 &&
    Array.isArray(data.tableRows) &&
    data.tableRows.length > 0
  );
}
export function chartInsert(chart, draft, afterLineId, confirmed) {
  if (!verifiedChart(chart) || !confirmed)
    throw new Error("请确认已核验的图形版本和图注。");
  if (
    !draft?.draftId ||
    !draft.draftRev ||
    (afterLineId && !draft.lines?.some((r) => r.lineId === afterLineId))
  )
    throw new Error("目标草稿已改变，请重新选择插入位置。");
  return {
    draftRev: draft.draftRev,
    confirmed: true,
    chartId: chart.id,
    chartRev: chart.revision,
    caption: chart.content,
    ...(afterLineId ? { afterLineId } : {}),
  };
}

// A small preview uses the entire series. Never connect through an unobserved point.
export function previewSeries(data, spec) {
  if (
    !data ||
    data.rowCount > 100 ||
    spec.y?.length !== 1 ||
    !["line", "bar"].includes(spec.kind)
  )
    return null;
  const ix = data.headers.indexOf(spec.x),
    iy = data.headers.indexOf(spec.y[0]);
  if (ix < 0 || iy < 0) return null;
  const rows = Array.from(
    { length: data.rowCount },
    (_, i) => data.rowAt(i).values,
  );
  const bar = spec.kind === "bar";
  const numeric =
    !bar &&
    rows.every((r) =>
      /^[+-]?(?:\d+\.?\d*|\.\d+)(?:e[+-]?\d+)?$/i.test(r[ix].trim()),
    );
  const xs = rows.map((r, i) => (numeric ? Number(r[ix]) : i));
  const ys = rows.map((r) => (r[iy].trim() === "" ? null : Number(r[iy])));
  const finite = ys.filter(Number.isFinite);
  if (!finite.length) return null;
  const min = Math.min(...finite, bar ? 0 : Infinity),
    max = Math.max(...finite, bar ? 0 : -Infinity);
  const left = Math.min(...xs) - (bar ? 0.5 : 0),
    right = Math.max(...xs) + (bar ? 0.5 : 0);
  if (!Number.isFinite(right - left) || !Number.isFinite(max - min))
    return null;
  const y = (v) => (max === min ? 107 : 184 - (154 * (v - min)) / (max - min));
  return {
    bar,
    zero: bar ? y(0) : null,
    width: Math.min(60, 272 / rows.length),
    ticks: Array.from({ length: max === min ? 1 : 5 }, (_, i) => {
      const v = min + (max - min) * (i / 4);
      return { y: y(v), label: String(Number(v.toPrecision(4))) };
    }),
    points: rows.map((r, i) => ({
      x: right === left ? 265 : 68 + (392 * (xs[i] - left)) / (right - left),
      y: ys[i] === null ? null : y(ys[i]),
      label: r[ix],
      value: r[iy],
    })),
  };
}
