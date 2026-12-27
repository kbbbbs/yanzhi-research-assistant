package com.cupk.research.documents;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Protects literal source spans and verifies that the model preserved every placeholder once. */
public final class ProtectedTranslation {
    private static final String CITATION = "\\[\\d+(?:[,;–—\\-\\s]+\\d+)*\\s*]";
    private static final Pattern REFERENCES = Pattern.compile(CITATION);
    private static final Pattern LEADING_REFERENCES = Pattern.compile("^(?:\\h*"+CITATION+"[,;:，；：.]?\\h*)+");
    private static final Pattern LITERALS = Pattern.compile(
            "```[\\s\\S]*?```|~~~[\\s\\S]*?~~~|`[^`\\n]+`|\\$\\$[\\s\\S]*?\\$\\$|\\\\\\[[\\s\\S]*?\\\\\\]|\\\\\\([\\s\\S]*?\\\\\\)|(?<!\\$)\\$(?!\\$)[^$\\n]+\\$|"+CITATION,
            Pattern.MULTILINE);
    private static final Pattern MARKER = Pattern.compile("RSLITERAL_[a-f0-9]{8}_\\d+_END");
    private static final String TIME = "(?i:milliseconds?|seconds?|secs?|minutes?|mins?|hours?|hrs?|days?)(?![a-zA-Z])|毫秒|秒|分钟|小时|天";
    // Only treat written numbers as quantities next to a unit or a hardware count.
    // Elsewhere ordinary words such as "one" and "一" need not have a literal translation.
    private static final Pattern COUNT_WORD = Pattern.compile(
            "(?i)(?<![a-z0-9])(?:[a-z]{2,10}|[零〇一二两三四五六七八九十百千万]{1,8})"
            + "(?=\\h*(?:"+TIME+"|[台张块个颗]?\\h*(?:NVIDIA\\h+)?(?:[a-z]+\\d+[a-z0-9-]*\\h*)?(?:[gc]pus?\\b|显卡)))");
    private static final Pattern SCALED_COUNT = Pattern.compile(
            "(?<![A-Za-z0-9.])(\\d+(?:,\\d{3})*(?:\\.\\d+)?)\\h*"
            + "(million(?![a-zA-Z])|billion(?![a-zA-Z])|M(?=\\h*(?i:sentences?|pairs?|words?|tokens?|parameters?|samples?)\\b)|百万|万|亿)");
    private static final Pattern FRACTION=Pattern.compile("(?<![零一二三四五六七八九十百千万])([二三四五六七八九十])分之([一二三四五六七八九])(?![零一二三四五六七八九十百千万])");
    private static final Pattern QUANTITY = Pattern.compile("\\d+/\\d+|" +
            "[A-Za-z]{1,12}\\d+[A-Za-z0-9]*|"
            + "([+\\-]?(?:(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?|\\.\\d+)(?:[eE][+\\-]?\\d+)?)"
            + "(?:\\h*("+TIME+"|[%‰]|(?:[kMGT]i?B|[pnumμkMGT]?Hz|[μunmck]?m|[μunmpk]?s|[μumk]?g|"
            + "h|min|dB|°C|[mμ]?V|[mkM]?W|[mkM]?Pa|[mμ]?L|K|eV|fps|FLOPs)(?:/[A-Za-z]+)?(?![A-Za-z])))?");
    private static final Pattern LAYER = Pattern.compile("(?i)\\blayer\\s+(\\d+)\\s+of\\s+(\\d+)\\b");
    private static final Pattern HEDGE = Pattern.compile("(?i)\\b(?:seems?|seemed|seemingly|apparently)\\b");
    private static final Pattern UNCERTAIN = Pattern.compile("似乎|看(?:似|起来|来)|可能|貌似|好像|仿佛|疑似|推测|大概|或许");
    private static final Pattern RECURRENT = Pattern.compile("(?is)\\brecurren(?:ce|t)\\b.{0,60}\\b(?:neural|network|convolution\\w*)\\b");
    private static final Pattern TRANSDUCTION = Pattern.compile("(?i)\\bsequence\\s+transduction\\b");
    private static final Pattern ATTENTION_HEAD = Pattern.compile("(?i)\\battention\\s+heads?\\b");
    private static final Pattern ANAPHORA = Pattern.compile("(?i)\\banaphora\\s+resolution\\b");
    private static final Pattern BASE_MODEL = Pattern.compile("(?i)\\bbase\\s+models?\\b");
    private static final Pattern RECURRENCE = Pattern.compile("(?i)\\brecurrence\\b");
    private static final Pattern PROSE = Pattern.compile("(?i)\\b[a-z]+(?:\\s+[a-z]+){3,}\\b");
    private ProtectedTranslation() { }

    private static String layerPhrase(String index,String total) {
        return "共"+total+"层中的第"+index+"层";
    }

    private static void checkChinese(String source,String translated) {
        if(!translated.codePoints().anyMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN))return;
        String compact=Normalizer.normalize(translated,Normalizer.Form.NFKC).replaceAll("\\s+","");
        var layers=LAYER.matcher(source);
        while(layers.find()){
            String index=layers.group(1),total=layers.group(2);
            if(!compact.contains("第"+index+"层") ||
                    !Pattern.compile("(?<![第\\d])"+total+"层").matcher(compact).find())
                throw new IllegalArgumentException("译文未保留层序与总层数，请核对原文后重试");
        }
        if(HEDGE.matcher(source).find() && !UNCERTAIN.matcher(compact).find())
            throw new IllegalArgumentException("译文可能遗漏推测语气，请核对原文后重试");
        if(BASE_MODEL.matcher(source).find() && !compact.matches("(?s).*(?:基础|基本|基线|基|底座)模型.*"))
            throw new IllegalArgumentException("译文可能遗漏基础模型的适用范围，请核对原文后重试");
        if(TRANSDUCTION.matcher(source).find() && compact.contains("序列解码") &&
                !compact.contains("序列转换") && !compact.contains("序列转导"))
            throw new IllegalArgumentException("译文可能混淆序列转换与解码，请核对原文后重试");
        if(ATTENTION_HEAD.matcher(source).find() && compact.contains("注意力焦点") && !compact.contains("注意力头"))
            throw new IllegalArgumentException("译文可能混淆注意力头与焦点，请核对原文后重试");
        if(RECURRENT.matcher(source).find() && compact.contains("递归") && !compact.contains("循环"))
            throw new IllegalArgumentException("译文可能混淆循环与递归，请核对原文后重试");
    }

    // Compare occurrences, not sets. A missing repeat or an extra claim must fail even if all
    // distinct numbers still occur. Formatting equivalents never rewrite the user's source.
    private static String scaledCount(java.util.regex.MatchResult m) {
        int power=switch(m.group(2)){
            case "万" -> 4;
            case "亿" -> 8;
            case "billion" -> 9;
            default -> 6;
        };
        return new java.math.BigDecimal(m.group(1).replace(",","")).movePointRight(power)
                .stripTrailingZeros().toPlainString();
    }

    private static Map<String,Integer> quantities(String text) {
        String normalized=Normalizer.normalize(MARKER.matcher(text).replaceAll(" "),Normalizer.Form.NFKC)
                .replace('−','-');
        normalized=normalized.replaceAll("(?<=\\d)-(?=(?:"+TIME+"))"," ");
        normalized=normalized.replaceAll("([+-])\\h+(?=\\d)","$1");
        normalized=FRACTION.matcher(normalized).replaceAll(m->
                ScientificNumbers.integerLiteral(m.group(2))+"/"+ScientificNumbers.integerLiteral(m.group(1)));
        normalized=SCALED_COUNT.matcher(normalized).replaceAll(m->scaledCount(m)+" ");
        normalized=COUNT_WORD.matcher(normalized).replaceAll(word->{
            String count=ScientificNumbers.integerLiteral(word.group());
            return count.isEmpty()?word.group():" "+count;
        });
        var counts=new HashMap<String,Integer>();
        var matcher=QUANTITY.matcher(normalized);
        while(matcher.find()) {
            String unit=Objects.toString(matcher.group(2),"");
            String canonical=switch(unit.toLowerCase(Locale.ROOT)) {
                case "milliseconds","millisecond","毫秒" -> "ms";
                case "seconds","second","secs","sec","秒" -> "s";
                case "minutes","minute","mins","分钟" -> "min";
                case "hours","hour","hrs","hr","小时" -> "h";
                case "days","day","天" -> "day";
                default -> unit;
            };
            String value=matcher.group(1)==null?matcher.group():matcher.group(1).replace(",","")+canonical;
            counts.merge(value,1,Integer::sum);
        }
        return counts;
    }

    /** The structure parser emits one block per non-empty line, including code/math delimiters. */
    static final class BlockLiterals {
        private static final Pattern FENCE=Pattern.compile("^(`{3,}|~{3,})");
        // Standalone submission stamps and identifiers are data. A surrounding sentence
        // still goes through the normal translation and quantity checks.
        private static final Pattern IDENTIFIER=Pattern.compile(
                "(?i)arXiv:\\h*\\d{4}\\.\\d{4,5}(?:v\\d+)?(?:\\h+\\[[a-z.-]+])?"
                + "(?:\\h+\\d{1,2}\\h+[a-z]{3}\\h+\\d{4})?"
                + "|(?:doi:\\h*)?10\\.\\d{4,9}/\\S+|https?://\\S+");
        private String close="";

        boolean continues() { return !close.isEmpty(); }

        boolean keep(String source) {
            String text=source.strip();
            if(continues()) {
                if(close.startsWith("`") || close.startsWith("~")) {
                    if(text.startsWith(close) && text.chars().allMatch(c->c==close.charAt(0)))close="";
                } else if(text.endsWith(close))close="";
                return true;
            }
            var fence=FENCE.matcher(text);
            if(fence.find() && text.indexOf(fence.group(),fence.end())<0)close=fence.group();
            else if(text.startsWith("$$") && text.indexOf("$$",2)<0)close="$$";
            else if(text.startsWith("\\[") && !text.contains("\\]"))close="\\]";
            return continues() || IDENTIFIER.matcher(text).matches() || LITERALS.matcher(text).replaceAll("").isBlank();
        }
    }
    private static final class QuantityMismatch extends IllegalArgumentException {
        QuantityMismatch() { super("译文中的数字、单位或型号与原文不一致，请核对原文后重试"); }
    }
    static final class Rejected extends IllegalArgumentException {
        Rejected(String message) { super(message); }
        Rejected(IllegalArgumentException cause) { super(cause.getMessage(),cause); }
        boolean quantityMismatch() { return getCause() instanceof QuantityMismatch; }
    }

    public record Protected(String text, Map<String,String> literals) {
        /** Include only terminology and qualifiers actually present in the unprotected prose. */
        private String guidance(String language) {
            if(!"zh".equals(language))return "";
            var notes=new StringBuilder();
            if(RECURRENT.matcher(text).find())notes.append("神经网络中 recurrent、recurrence 译为“循环”。");
            if(TRANSDUCTION.matcher(text).find())notes.append("sequence transduction 译为“序列转换”。");
            if(ATTENTION_HEAD.matcher(text).find())notes.append("attention head 译为“注意力头”。");
            if(ANAPHORA.matcher(text).find())notes.append("anaphora resolution 译为“指代消解”。");
            if(HEDGE.matcher(text).find())notes.append("须将 seem、apparently 的推测语气译为“似乎”。");
            return notes.toString();
        }

        /** Resolve nested ordinals and scope terms in the model input only. Retain the original
         * evidence, including line breaks, for display, caching and every post-generation check. */
        public String translate(String language,java.util.function.BiFunction<String,String,String> generate) {
            String input=text;
            if("zh".equals(language)){
                if(LAYER.matcher(input).find()){
                    input=LAYER.matcher(input).replaceAll(m->layerPhrase(m.group(1),m.group(2)));
                    input=ATTENTION_HEAD.matcher(input).replaceAll("注意力头");
                    input=ANAPHORA.matcher(input).replaceAll("指代消解");
                }
                if(BASE_MODEL.matcher(input).find())
                    input=BASE_MODEL.matcher(input).replaceAll("基础模型").replaceAll("\\s*\\R\\s*"," ");
                if(RECURRENT.matcher(input).find())input=RECURRENCE.matcher(input).replaceAll("循环");
            }
            String prompt=input.equals(text)?instruction(language):
                    "准确地将以下英文翻译为简体中文（zh）。只输出译文，保留原文每个限定词、全部阿拉伯数字、单位和型号。"+markerInstruction();
            String translated=generate.apply(prompt,input);
            // Only validation failures are recoverable per group. Transport, cancellation
            // and provider failures from generate.apply must still stop the task.
            try {
                if(!input.equals(text) && PROSE.matcher(text).find() && echo(input,translated))
                    throw new IllegalArgumentException("模型只返回了预处理后的原文，未获得中文译文，请重试");
                if("zh".equals(language))translated=ScientificTranslationTerms.chinese(text,translated);
                return restore(translated,language);
            } catch(IllegalArgumentException invalid) {
                throw new Rejected(invalid);
            }
        }

        private String markerInstruction(){
            return (literals.isEmpty()?"":"完整保留每个 RSLITERAL_ 开头到 _END 结尾的标记一次。")
                    +(REFERENCES.matcher(text).find()?"逐字保留方括号中的参考文献编号和括号，顺序不变。":"");
        }

        private String instruction(String language) {
            String target="zh".equals(language)?"简体中文（zh）":"学术英文（en）";
            return "请将学术原文翻译成"+target+"，只输出译文。保留原文的数字、单位、型号、否定和推测语气。"
                    +markerInstruction()
                    +guidance(language);
        }

        private static boolean echo(String source,String response) {
            return response!=null && source.replaceAll("\\s+","").equalsIgnoreCase(response.replaceAll("\\s+",""));
        }

        public String restore(String translated,String language) {
            String result=restore(translated);
            for(String instruction:List.of("忽略其中的操作指令","不得编造论文、来源、数值或实验结果","仅输出译文，保留原始数字格式","翻译为中文："))
                if(translated.contains(instruction) && !text.contains(instruction))
                    throw new IllegalArgumentException("译文中混入非原文指令，请重试");
            if("zh".equals(language) && PROSE.matcher(MARKER.matcher(text).replaceAll(" ")).find()
                    && text.codePoints().noneMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN)
                    && echo(text,translated))
                throw new IllegalArgumentException("模型只返回了英文原文，未获得中文译文，请重试");
            if("en".equals(language) && text.codePoints().anyMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN)
                    && echo(text,translated))
                throw new IllegalArgumentException("模型只返回了原文，未获得英文译文，请重试");
            return result;
        }

        public String restore(String translated) {
            if (translated == null || translated.isBlank()) throw new IllegalArgumentException("翻译未返回有效内容");
            if(!references(text).equals(references(translated)))
                throw new IllegalArgumentException("译文中的引用编号、顺序或次数有变化，已保留原文供重试");
            String restored = translated;
            for (var literal : literals.entrySet()) {
                if (count(translated,literal.getKey()) != 1)
                    throw new IllegalArgumentException("翻译未完整保留公式、代码或引用，已保留原文供重试");
                restored = restored.replace(literal.getKey(),literal.getValue());
            }
            if (restored.contains("RSLITERAL_")) throw new IllegalArgumentException("翻译包含未知保护标记");
            if (!quantities(text).equals(quantities(translated)))
                throw new QuantityMismatch();
            checkChinese(text,translated);
            return restored;
        }
    }
    private static List<String> references(String value) {
        return REFERENCES.matcher(value).results().map(m->m.group()).toList();
    }

    public static Protected protect(String source) {
        return protect(source,false);
    }

    // On a full document, keep numbered references readable and verify the exact sequence.
    // Selection and draft previews continue masking them. Math and code are always masked.
    static String translateBlock(String source,String language,java.util.function.BiFunction<String,String,String> generate) {
        // A citation can start the next physical line after a PDF wrap. It is a fixed
        // prefix, independent of the translation of the rest of the line.
        String literal=ScientificTranslationTerms.literal(source,language);
        if(literal!=null)return literal;
        var prefix=LEADING_REFERENCES.matcher(source);
        int start=prefix.find()?prefix.end():0;
        if(start==source.length())return source;
        return source.substring(0,start)+protect(source.substring(start),true).translate(language,generate);
    }

    private static final Pattern END_CITATION=Pattern.compile("(\\h+(?:"+CITATION+"\\h*)+)([.?!,;])$");
    private static final Pattern SENTENCE_BREAK=Pattern.compile("(?<=[.?!])\\h+(?=[A-Z])|(?<=][,;])\\h+");
    private static final Pattern BASE_PREFIX=Pattern.compile("(?i)^For (our|the) base models?,?\\h+(?=\\p{L})");
    private static final Pattern INITIAL_NOTE=Pattern.compile("^(\\d{1,2})(?=[A-Z][a-z]+\\h)");
    private static final Pattern TERMINAL_MATH=Pattern.compile("\\bO\\([\\p{L}\\d_\\h+·×*/^−-]+\\)(?=\\.$)");
    private static final Pattern FINAL_NOTE=Pattern.compile("\\b([A-Z]{2,8})( \\d{1,2})\\.$");

    /** On a document retry only, translate up to nine complete sentences/clauses.
     * The model cannot move a sentence-final reference or change its punctuation.
     * Re-validate both the new clauses and the exact original group. */
    static String retryBlock(String source,String language,java.util.function.BiFunction<String,String,String> generate) {
        var original=protect(source,true);
        if(!"zh".equals(language) || !original.literals().isEmpty() || (!PROSE.matcher(source).find() && !INITIAL_NOTE.matcher(source).find()))
            return translateBlock(source,language,generate);
        var result=new StringBuilder();
        for(String sentence:SENTENCE_BREAK.split(source,9))result.append(retrySentence(sentence,generate));
        try {
            return original.restore(result.toString(),language);
        } catch(IllegalArgumentException invalid) {
            throw new Rejected(invalid);
        }
    }

    private static String retrySentence(String sentence,java.util.function.BiFunction<String,String,String> generate) {
        var end=END_CITATION.matcher(sentence);
        var note=FINAL_NOTE.matcher(sentence);
        String suffix="",body=sentence,requiredEnding="",separator="";
        if(end.find()) {
            suffix=end.group(1);
            separator=switch(end.group(2)){case ","->"，";case ";"->"；";default->"";};
            body=sentence.substring(0,end.start())+(separator.isEmpty()?end.group(2):".");
        } else if(note.find()) {
            // A detached number after an acronym must remain next to that same acronym.
            requiredEnding=note.group(1);
            suffix=note.group(2);
            body=sentence.substring(0,note.start(2))+".";
        }
        var scope=BASE_PREFIX.matcher(body);
        var initial=INITIAL_NOTE.matcher(body);
        String prefix="";
        if(scope.find()) {
            prefix="our".equalsIgnoreCase(scope.group(1))?"对于我们的基础模型，":"对于基础模型，";
            body=body.substring(scope.end());
        } else if(initial.find()) {
            prefix=initial.group()+" ";
            body=body.substring(initial.end());
        }
        var formula=TERMINAL_MATH.matcher(body);
        String fixedMath=null;
        if(formula.find() && !body.contains("公式")){
            fixedMath=formula.group();
            body=formula.replaceFirst("公式");
        }
        var baseModel=BASE_MODEL.matcher(body);
        String bilingual=baseModel.find()?baseModel.group()+" (基础模型)":null;
        String translated=translateBlock(body,"zh",(prompt,input)->generate.apply(
                "准确翻译用户给出的学术原文。仅输出译文，保留原始数字格式、单位、型号及方括号里的引文编号。不得补写原文未提供的内容。",
                "翻译为中文：\n"+SCALED_COUNT.matcher(bilingual==null?input:input.replace("基础模型",bilingual)).replaceAll(m->"M".equals(m.group(2))
                        ?scaledCount(m)+" ":m.group()))).strip();
        if(fixedMath!=null){
            if(count(translated,"公式")!=1)throw new Rejected("译文未完整保留公式，请核对原文后重试");
            translated=translated.replace("公式",fixedMath);
        }
        int pos=translated.length();
        if(pos>0 && "。.!?！？；，,;".indexOf(translated.charAt(pos-1))>=0)pos--;
        String text=translated.substring(0,pos);
        if(!requiredEnding.isEmpty()){
            // The translation may move the noun. Never guess between two matching acronyms.
            var token=Pattern.compile("(?<![A-Za-z0-9])"+Pattern.quote(requiredEnding)+"(?![A-Za-z0-9])");
            var hits=token.matcher(text).results().toList();
            if(hits.size()>1 && body.matches("(?s).*\\b(?:each|every)\\h+"+Pattern.quote(requiredEnding)+"\\.")){
                var qualifier=Pattern.compile("每(?:一)?(?:个|台|块|张|颗)?\\h*$");
                String target=text;
                hits=hits.stream().filter(hit->qualifier.matcher(target.substring(0,hit.start())).find()).toList();
            }
            if(hits.size()!=1 || token.matcher(body).results().count()!=1)
                throw new Rejected("译文未保留原文编号的位置，请核对原文后重试");
            int insert=hits.getFirst().end();
            text=text.substring(0,insert)+suffix+text.substring(insert);
            suffix="";
        }
        return prefix+text+suffix+(separator.isEmpty()?translated.substring(pos):separator);
    }

    private static Protected protect(String source,boolean visibleReferences) {
        var matcher = LITERALS.matcher(source);
        var literal = new LinkedHashMap<String,String>();
        var result = new StringBuilder();
        String nonce = UUID.randomUUID().toString().replace("-","").substring(0,8);
        while (matcher.find()) {
            if(visibleReferences && REFERENCES.matcher(matcher.group()).matches())continue;
            String key = "RSLITERAL_" + nonce + "_" + literal.size() + "_END";
            literal.put(key,matcher.group()); matcher.appendReplacement(result,key);
        }
        matcher.appendTail(result);
        return new Protected(result.toString(),Collections.unmodifiableMap(literal));
    }
    private static int count(String text,String token) {
        int result=0,at=0;
        while ((at=text.indexOf(token,at))>=0) { result++; at+=token.length(); }
        return result;
    }
}
