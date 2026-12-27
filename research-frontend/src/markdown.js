import { marked } from "marked";
import DOMPurify from "dompurify";
import katex from "katex";

export function renderMarkdown(value) {
  const formulas = [];
  const protectedText = String(value || "").replace(
    /```[\s\S]*?```|`[^`\n]+`|\$\$([\s\S]+?)\$\$|\$([^$\n]+?)\$|\\\[([\s\S]+?)\\\]|\\\(([\s\S]+?)\\\)/g,
    (match, displayDollar, inlineDollar, displayBracket, inlineBracket) => {
      if (match.startsWith("`")) return match;
      const expression =
        displayDollar || inlineDollar || displayBracket || inlineBracket;
      const rendered = katex.renderToString(expression, {
        displayMode: Boolean(displayDollar || displayBracket),
        throwOnError: false,
        trust: false,
        strict: "ignore",
      });
      const token = `RESEARCHFORMULA${formulas.length}TOKEN`;
      formulas.push(rendered);
      return token;
    },
  );
  let html = marked.parse(protectedText);
  formulas.forEach((formula, index) => {
    html = html.replace(`RESEARCHFORMULA${index}TOKEN`, formula);
  });
  return DOMPurify.sanitize(html);
}
