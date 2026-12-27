package com.cupk.research.documents;

import java.util.Locale;
import java.util.regex.Pattern;

/** Narrow, source-conditioned terminology rules. No glossary runs inside protected code or math. */
final class ScientificTranslationTerms {
    private ScientificTranslationTerms() {}
    private static final Pattern METRIC=Pattern.compile("[A-Z]{2,10}\\h+\\d{1,4}\\h+(?:F[1-9]|BLEU|ROUGE|WER|CER|PER)");
    private static final Pattern DEFINITION=Pattern.compile("(?i)^where\\h+\\w+\\h*=\\h*\\w+\\([\\w,\\h+·*/−-]+\\)$");
    private static final Pattern HEADING=Pattern.compile("(?i)^(English |Chinese )?Constituency Parsing$");
    private static final Pattern NEURAL=Pattern.compile("(?i)\\b(?:attention|neural|encoders?|decoders?|models?|layers?|train(?:ing|ed))\\b");
    private static final Pattern BOUND=Pattern.compile("(?i)\\b(less than|more than|greater than|over(?=\\s+[\\d.]+\\s+(?:BLEU|points?)\\b))\\s+"
            + "(\\d+/\\d+|\\d+(?:\\.\\d+)?)(?![\\d,./]\\d)");
    private static final Pattern LOW=Pattern.compile("(?:少于|小于|低于|不到|不足|<)\\h*$");
    private static final Pattern HIGH=Pattern.compile("(?:多于|大于|高于|超过|超出|>)\\h*$");
    private static final Pattern NEGATED=Pattern.compile("(?:不|没有|并非|未|不应|至少|至多|最多|不少于|不高于|不低于|不超过|不小于|不大于|等于|[=≤≥])\\h*$");
    private static final Pattern GAIN=Pattern.compile("(提高|提升|高出|增加)了?\\h*$");
    private static final Pattern RATIO=Pattern.compile("仅为([^。，；！？\\n]{1,38}的)\\h*$");

    private static final Pattern ONLY_SETTING=Pattern.compile("\\b([A-Z][A-Z0-9_-]{1,15})[- ]only\\h+(?:setting|condition|experiment)s?\\b");
    private static final Pattern SINGLE_HEAD=Pattern.compile("(?i)\\bsingle (?:attention )?head\\b");
    private static final Pattern SINGLE_HEAD_ZH=Pattern.compile("(?:单(?:个|一)?|一个|一颗|1个)(?:注意力)?头");
    private static final Pattern BEAM=Pattern.compile("(?i)\\bbeam size (?:of )?(\\d+)\\b");
    private static final Pattern CENTER=Pattern.compile("(?i)\\bcent(?:er|r)ed (?:on|around) [^.!?]{0,36}\\boutput positions?\\b");

    // These qualifiers control applicability. A numerically correct result is not
    // enough if the translated model changed the subject of the measurement.
    static boolean needsScopeReview(String source,String target,String language){
        if(!"zh".equals(language))return false;
        String compact=target.replaceAll("\\s+","");
        if(SINGLE_HEAD.matcher(source).find() && !SINGLE_HEAD_ZH.matcher(compact).find())return true;
        if(CENTER.matcher(source).find() && (!compact.contains("输出位置") || !compact.contains("中心")
                || compact.contains("输入序列中心")))return true;
        var only=ONLY_SETTING.matcher(source);
        while(only.find()){
            String scope=Pattern.quote(only.group(1));
            if(!Pattern.compile("(?:仅|只|单独)(?:用|使用|采用|基于|包括|有)?"+scope+"|"+scope+"(?:单独|独立|专用|[-‐]?only)").matcher(compact).find())
                return true;
            if(source.toLowerCase(Locale.ROOT).contains("semi-supervised") && !compact.contains("半监督"))return true;
        }
        var size=BEAM.matcher(source);
        while(size.find()){
            if(!Pattern.compile("(?i)(?:束宽(?:度)?|波束大小|束大小|束搜索宽度|beamsize)(?:为|是|=)?"+size.group(1)+"(?!\\d)")
                    .matcher(compact).find())return true;
        }
        return false;
    }

    static String literal(String source,String language){
        if(METRIC.matcher(source).matches())return source;
        if(!"zh".equals(language))return null;
        if(DEFINITION.matcher(source).matches())return "其中 "+source.substring(5).stripLeading();
        var name=HEADING.matcher(source);
        if(name.matches())return (name.group(1)==null?"":name.group(1).equalsIgnoreCase("English ")?"英语":"汉语")+"成分句法分析";
        return null;
    }

    static String chinese(String source,String target) {
        if(target==null || target.isBlank())return target;
        String text=source.toLowerCase(Locale.ROOT);
        if(NEURAL.matcher(text).find()){
            if(text.contains("transformer") && !text.matches("(?s).*\\b(?:electrical|power|voltage|winding|circuit)\\b.*"))
                target=target.replace("变压器","Transformer");
            if(text.contains("recurrence") && !text.contains("recurs"))target=target.replace("递归","循环");
            if(text.contains("different heads") && text.contains("attention") && !text.contains("angle"))
                target=target.replace("不同的角度","不同的注意力头").replace("不同角度","不同注意力头");
            if(text.contains("base model"))target=target.replace("基础模型（基础模型）","基础模型");
        }
        if(text.contains("positional encoding") && !text.contains("displacement"))
            target=target.replace("位移编码","位置编码");
        var beam=BEAM.matcher(source);
        if(text.contains("beam search") && !text.contains("candidate") && beam.find()){
            String width=beam.group(1);
            target=target.replaceAll("(?i)带\\h*"+width+"\\h*个候选词的\\h*beam\\h*搜索","束宽为 "+width+" 的束搜索");
        }
        if(text.contains("point-wise") && !text.contains("dot product") && !text.contains("dot-product"))
            target=target.replace("点积","逐位置");
        var bounds=BOUND.matcher(source);
        while(bounds.find())target=restoreBound(target,bounds.group(2),bounds.group(1).equalsIgnoreCase("less than"));
        return target;
    }

    private static String restoreBound(String target,String value,boolean lower){
        String digits="零一二三四五六七八九";
        String expression=Pattern.quote(value);
        if(value.matches("[1-9]/[2-9]"))
            expression+="|"+digits.charAt(value.charAt(2)-'0')+"分之"+digits.charAt(value.charAt(0)-'0');
        var matches=Pattern.compile("(?<![\\d./])(?:"+expression+")(?!\\d|[./]\\d)").matcher(target).results().toList();
        if(matches.size()!=1)throw uncertain();
        int at=matches.getFirst().start();
        String before=target.substring(0,at),after=target.substring(at);
        var relation=(lower?LOW:HIGH).matcher(before);
        if(relation.find()){
            if(NEGATED.matcher(before.substring(0,relation.start())).find())throw uncertain();
            return target;
        }
        // Only complete an unambiguous, neutral magnitude. Never reverse an explicit relation.
        var neutral=(lower?RATIO:GAIN).matcher(before);
        if(!neutral.find() || NEGATED.matcher(before.substring(0,neutral.start())).find())throw uncertain();
        String head=before.substring(0,neutral.start());
        if(lower){
            if(neutral.group(1).matches(".*[不未高低少多于超等<>≤≥].*"))throw uncertain();
            return head+"不到"+neutral.group(1)+after;
        }
        return head+("高出".equals(neutral.group(1))?"领先幅度":neutral.group(1)+"幅度")+"超过 "+after;
    }

    private static ProtectedTranslation.Rejected uncertain(){
        return new ProtectedTranslation.Rejected("译文未能唯一对应原文的严格比较关系，请核对原文后重试");
    }
}
