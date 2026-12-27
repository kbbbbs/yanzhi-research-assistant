// Navigation is a projection. Keep all source blocks, coordinates and citation IDs intact.
const numericLabel = /^[1-9]\d?(?:\.\d{1,2}){0,2}\.?$/;
const headingText = /^(?:\p{Lu}|\p{Lo})/u;
const lineBox = value => Array.isArray(value) && value.length === 4 && value.every(Number.isFinite);

function splitLabel(number, title) {
  if (!title || number.page !== title.page || !number.id || !title.id ||
      !["paragraph", "heading", "header"].includes(number.type) ||
      !["paragraph", "heading"].includes(title.type)) return null;
  const label = String(number.text || "").trim(), text = String(title.text || "").trim();
  if (!numericLabel.test(label) || !headingText.test(text) || text.length > 140 ||
      /[.!?。！？]$/u.test(text)) return null;
  const a = number.bbox, b = title.bbox;
  if (!lineBox(a) || !lineBox(b)) return null;
  const height = Math.min(a[3]-a[1], b[3]-b[1]);
  const gap = b[0]-a[2];
  if (height <= 0 || Math.abs(a[1]-b[1]) > height*.4 || gap < 0 || gap > .05) return null;
  return {id:"outline-"+title.id, title:label+" "+text, blockId:title.id, page:title.page,
    level:label.replace(/\.$/,"").split(".").length, levelBasis:"SAME_LINE_NUMBER"};
}

export function readerOutline(sections, blocks) {
  const order = new Map(blocks.map((block,i) => [block.id,i]));
  const found = [];
  for (let i=1; i<blocks.length; i++) {
    const item = splitLabel(blocks[i-1],blocks[i]);
    if (item) found.push(item);
  }
  const numbered = found.length >= 2 || sections.filter(s=>s.levelBasis==="SOURCE_NUMBERING").length >= 2;
  const anchors = new Set(found.map(item=>item.blockId));
  const result = sections.filter(section=>{
    if (anchors.has(section.blockId)) return false;
    const title = (section.title || section.text || section.label || "").trim();
    if (section.levelBasis === "MARKDOWN_ATX") return true;
    if (/^arxiv\s*:/i.test(title)) return false;
    if (section.levelBasis === "SOURCE_FONT_SIZE") {
      if (numbered && !/^(?:appendix\b|appendices\b|supplement\b|附录)/i.test(title)) return false;
      if (!/\p{L}{2}/u.test(title)) return false;
    }
    if (section.levelBasis === "SOURCE_NUMBERING" && /^\d/.test(title)) {
      const match = /^(\S+)\s+(.+)$/u.exec(title);
      if (!match || !numericLabel.test(match[1]) || !headingText.test(match[2])) return false;
    }
    return true;
  });
  if (!found.length) return result;
  return result.concat(found).sort((a,b) =>
    (Number(a.page)||0)-(Number(b.page)||0) || (order.get(a.blockId)??0)-(order.get(b.blockId)??0));
}
