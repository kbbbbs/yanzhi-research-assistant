export function citationLabel(title) {
  const lines = [];
  let remaining = Array.from(String(title).replace(/\s+/g, " ").trim());
  while (remaining.length > 22) {
    const space = remaining.slice(0, 23).lastIndexOf(" ");
    const end = space > 0 ? space : 22;
    lines.push(remaining.slice(0, end).join("").trim());
    remaining = Array.from(remaining.slice(end).join("").trim());
  }
  if (remaining.length) lines.push(remaining.join(""));
  if (lines.length > 3) {
    lines[2] = `${Array.from(lines[2]).slice(0, 21).join("").trimEnd()}…`;
  }
  return lines.slice(0, 3).join("\n");
}

export function citationElements(data) {
  return [
    ...(data.nodes || []).map((node) => {
      const fullTitle = String(node.label || node.title || node.id);
      return {
        data: {
          ...node,
          id: String(node.id),
          fullTitle,
          displayLabel: citationLabel(fullTitle),
        },
      };
    }),
    ...(data.edges || []).map((edge, index) => ({
      data: {
        ...edge,
        id: `edge-${index}`,
        source: String(edge.source),
        target: String(edge.target),
      },
    })),
  ];
}

export function citationStyles() {
  return [
    {
      selector: "node",
      style: {
        label: "data(displayLabel)",
        "text-wrap": "wrap",
        "text-max-width": 140,
        "font-family": "Arial, sans-serif",
        "font-size": 12,
        "line-height": 1.25,
        "background-color": "#0c7369",
        color: "#1c3330",
        width: 26,
        height: 26,
        "text-valign": "bottom",
        "text-margin-y": 9,
        "text-background-color": "#fcfdf9",
        "text-background-opacity": 0.96,
        "text-background-padding": 3,
        "text-background-shape": "roundrectangle",
      },
    },
    {
      selector: "edge",
      style: {
        width: 1.2,
        opacity: 0.55,
        "line-color": "#9dbdb6",
        "target-arrow-color": "#80a69e",
        "target-arrow-shape": "triangle",
        "arrow-scale": 0.8,
        "curve-style": "bezier",
      },
    },
    {
      selector: ".graph-muted",
      style: { opacity: 0.13, "text-opacity": 0.2 },
    },
    {
      selector: "edge.graph-connected",
      style: {
        width: 2,
        opacity: 0.9,
        "line-color": "#0c7369",
        "target-arrow-color": "#0c7369",
      },
    },
    {
      selector: "node:selected",
      style: {
        "background-color": "#b86d2a",
        "border-width": 3,
        "border-color": "#eed7ba",
      },
    },
  ];
}

export function citationLayout(nodeCount, width, height) {
  return {
    name: "grid",
    cols: Math.min(
      nodeCount || 1,
      Math.max(1, Math.round(Math.sqrt((nodeCount * width) / height))),
    ),
    avoidOverlap: true,
    avoidOverlapPadding: 32,
    nodeDimensionsIncludeLabels: true,
    padding: 32,
    animate: false,
  };
}
