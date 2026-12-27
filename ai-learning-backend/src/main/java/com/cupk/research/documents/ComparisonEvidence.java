package com.cupk.research.documents;

import java.util.*;
import java.util.regex.*;

/** Extracts only literal fields from one selected experimental setting per file. */
final class ComparisonEvidence {
    static final List<String> COLUMNS=List.of("task","dataset","split","method","metric","limitations");
    private static final Set<String> OMIT=Set.of("header","footer","caption","table_caption","biography",
            "reference","bibliography","background","related_work","citation","table","code","formula");
    private static Pattern rx(String pattern) {return Pattern.compile(pattern,Pattern.CASE_INSENSITIVE);}
    private static final Pattern SENTENCE=Pattern.compile("[。！？；;!?\\r\\n]|\\.(?=\\s|$)|[，,](?=\\h*[\\p{L} ]{1,20}\\h*[:：])");
    private static final Pattern OMIT_TEXT=rx("^(?:题名|标题|作者|年份|版本|参考文献|致谢|附录|references|bibliography)(?:\\h|[:：]|$)"
            +"|未来|拟验证|尚待|计划|预期|后续将|未来工作|相关工作|他人研究|据文献|文献\\s*\\[|et al\\.|\\[\\d+\\]|"
            +"\\b(?:we plan|we propose to test|future work|prior work|hypothesi[sz]e|will (?:test|evaluate))\\b");
    private static final Pattern UNSPECIFIED=rx("^(?:(?:尚)?未(?:报告|说明|提及|提供|给出|披露|公布)|不详|未知|n/?a|not (?:specified|reported|provided)|unknown|[-–—]+)$");
    private static final Pattern LABEL=rx("^(研究任务|实验任务|任务|task|objective|数据集|实验数据集|dataset|data set|样本划分|数据划分|划分|split|data split|"
            +"实验方法|方法|模型|method|model|指标|评价指标|评测指标|metric[s]?|局限(?:性)?|限制|limitation[s]?)\\h*[:：]\\h*(.+)$");
    private static final Pattern TASK=rx("(?:图像|音频|语音|文本|图片|声音|视频|目标|序列|情感)(?:分类|建模|生成|检测|识别|预测|分割)"
            +"|机器翻译|(?:image|speech|audio|text|video) (?:classification|generation|modeling|recognition|segmentation)|machine translation|object detection");
    private static final Pattern DATASET=rx("(?<![\\w-])(?!(?:dataset|offset)\\b)(?:[a-z][a-z\\d-]*(?:set|image|audio|video)(?:-\\w+)?|cifar-?\\d+|imagenet|mnist|wmt\\s*\\d+|"
            +"squad|coco|common voice|librispeech|sample-[a-z0-9]+)(?![\\w-])");
    private static final Pattern DATA_NAME=rx("(?:在|基于|使用|采用|\\bon\\s+|\\busing\\s+)\\h*([a-z][a-z0-9_.-]{1,46})\\h*(?:数据集|\\bdataset\\b|上|的\\h*split)");
    private static final Pattern SPLIT=rx("(?<!\\w)split[-_ ][\\w-]+|(?:训练集?|验证集?|测试集?)\\s*[:：]?\\s*\\d+(?:\\.\\d+)?\\s*(?:%|％|张|条|段|个|份|例)"
            +"|\\d{1,3}\\s*[:：/]\\s*\\d{1,3}(?:\\s*[:：/]\\s*\\d{1,3})?|\\d+[- ]fold cross[- ]validation");
    private static final Pattern METHOD=rx("([a-z][\\w-]{0,36}\\h*(?:与|和|\\bvs\\b\\.?|\\bversus\\b|\\band\\b)\\h*[a-z][\\w-]{0,36})"
            +"|(?:采用|使用|基于|\\busing\\s+|\\bwe use\\s+)(?:了)?\\h*([a-z][\\w-]{1,40}|[\\p{IsHan}]{0,12}(?:注意力|神经网络|卷积网络|回归|随机森林))"
            +"|(?:局部|全局|自)注意力|\\b(?:transformer|lstm|svm|cnn|rnn|resnet-?\\d+)\\b");
    static final Pattern METRIC=rx("负对数似然|分类准确率|准确率|正确率|精确率|召回率|分类精度|精度|平均绝对误差|均方根误差|均方误差|错误率|"
            +"(?<![a-z0-9_])(?:NLL|accuracy|precision|recall|F1(?:[- ]score)?|perplexity|PSNR|SSIM|MAE|RMSE|MSE|AUC|IoU|BLEU|loss|error|latency|throughput)(?![a-z0-9_])");
    private static final Pattern LIMIT=rx("局限|不足之处|受限于|仅适用|尚未验证|未覆盖|未评估|\\b(?:limitations?|limited to|did not evaluate|cannot generalize)\\b");
    private static final Pattern SETTING=rx("(?:[一二三四五六七八九十百两\\d]+\\s*层|\\d+[- ]layers?|"
            +"(?:训练预算|评测协议|训练轮次|信噪比|噪声(?:水平|条件)?|protocol|budget|snr|noise(?: level)?)\\h*(?:[:：=]|为|is)\\h*[^，,。;；]{1,60})");
    private static final Pattern BAD_CONDITIONS=rx("不同(?:的)?(?:训练预算|评测协议|实验条件)|不可比|不同划分|different (?:splits?|protocols?|training budgets?)");
    record Field(String value,Map<String,Object> source) {}
    static final class Experiment {
        final Map<String,Field> fields=new LinkedHashMap<>();
        final Map<String,Field> settings=new LinkedHashMap<>();
        boolean unsafe;
        String value(String column) {return fields.containsKey(column)?fields.get(column).value():"";}
        private String searchText() {
            return String.join(" ",fields.values().stream().map(f->f.source().get("quote").toString()).distinct().toList());
        }
    }
    private ComparisonEvidence() {}

    static Experiment extract(Map<String,Object> paper,String topic) {
        if(unreliable(paper) || Boolean.TRUE.equals(paper.get("archived")))return new Experiment();
        var groups=new ArrayList<Experiment>();
        var group=new Experiment();
        var excludedPages=new HashSet<Object>();
        if(paper.get("pages") instanceof List<?> pages)for(Object entry:pages) {
            if(entry instanceof Map<?,?> page && unreliable(page))excludedPages.add(page.get("page"));
        }
        boolean background=false;
        if(paper.get("blocks") instanceof List<?> blocks)for(Object obj:blocks) {
            if(!(obj instanceof Map<?,?> block) || !(block.get("text") instanceof String raw))continue;
            String kind=Objects.toString(block.get("type"),"paragraph").toLowerCase(Locale.ROOT);
            if("heading".equals(kind)) {
                background=raw.matches("(?i).*(?:references|bibliography|related work|background|参考文献|相关工作|背景).*");
                continue;
            }
            if(background || OMIT.contains(kind) || unreliable(block) || excludedPages.contains(block.get("page"))
                    || Objects.toString(block.get("id"),"").isBlank() || !(block.get("page") instanceof Number p) || p.intValue()<1)continue;
            var breaks=SENTENCE.matcher(raw);
            int cursor=0;
            while(cursor<raw.length()) {
                int start=cursor;
                int end=breaks.find()?breaks.end():raw.length();
                cursor=end;
                while(start<end && Character.isWhitespace(raw.charAt(start)))start++;
                while(start<end && Character.isWhitespace(raw.charAt(end-1)))end--;
                if(end<=start || end-start>2500)continue;
                String quote=raw.substring(start,end);
                if(OMIT_TEXT.matcher(quote).find() || quote.endsWith("？") || quote.endsWith("?"))continue;
                String sentence=quote.replaceFirst("[。.！!;；，,]$","").strip();
                var hits=fields(sentence);
                var settings=SETTING.matcher(sentence);
                boolean unsafe=BAD_CONDITIONS.matcher(sentence).find();
                if(hits.isEmpty() && !settings.find() && !unsafe)continue;
                // Repeated experiment identifiers start another record. Never fill missing
                // dimensions of one dataset using the results from another experiment.
                if(startsNew(group,hits)) {
                    groups.add(group);
                    group=new Experiment();
                }
                var anchor=source(paper,block,raw,start,end);
                for(var hit:hits.entrySet())group.fields.putIfAbsent(hit.getKey(),new Field(hit.getValue(),anchor));
                settings.reset();
                while(settings.find())group.settings.putIfAbsent(normalize(settings.group()),new Field(settings.group(),anchor));
                group.unsafe|=unsafe;
            }
        }
        groups.add(group);
        if(groups.size()==1)return group;
        double[] scores=ScientificBm25.scores(topic,groups.stream().map(Experiment::searchText).toList());
        int best=0;
        for(int i=1;i<groups.size();i++) {
            if(scores[i]>scores[best] || (scores[i]==scores[best] && groups.get(i).fields.size()>groups.get(best).fields.size()))best=i;
        }
        return groups.get(best);
    }

    private static boolean unreliable(Map<?,?> row) {
        return Boolean.TRUE.equals(row.get("needsReview")) || "DEEPSEEK_OCR".equals(row.get("method"))
                || Set.of("FAILED","OCR_UNVERIFIED","PENDING").contains(Objects.toString(row.get("status"),""));
    }
    static String normalize(String s) {return s.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+"," ");}
    private static boolean startsNew(Experiment current,Map<String,String> fields) {
        for(String key:List.of("dataset","split","task","metric")) {
            if(fields.containsKey(key) && current.fields.containsKey(key)
                    && !normalize(fields.get(key)).equals(normalize(current.value(key))))return true;
        }
        return false;
    }
    private static Map<String,Object> source(Map<String,Object> paper,Map<?,?> block,String raw,int start,int end) {
        var source=new LinkedHashMap<String,Object>();
        source.put("paperId",paper.get("id"));source.put("versionId",paper.get("id"));
        source.put("parseRev",paper.getOrDefault("parseRevision",1));source.put("parseRevision",source.get("parseRev"));
        source.put("blockId",block.get("id"));source.put("page",block.get("page"));
        source.put("start",start);source.put("end",end);source.put("quote",raw.substring(start,end));
        source.put("codePointStart",raw.codePointCount(0,start));source.put("codePointEnd",raw.codePointCount(0,end));
        if(block.containsKey("bbox"))source.put("bbox",block.get("bbox"));
        for(String key:List.of("title","indexVersion","sha256","sourceVersion","documentVersion"))
            if(paper.get(key)!=null)source.put(key,paper.get(key));
        return source;
    }

    private static Map<String,String> fields(String line) {
        var fields=new LinkedHashMap<String,String>();
        var label=LABEL.matcher(line);
        if(label.matches()) {
            String key=switch(label.group(1).toLowerCase(Locale.ROOT)) {
                case "研究任务","实验任务","任务","task","objective" -> "task";
                case "数据集","实验数据集","dataset","data set" -> "dataset";
                case "样本划分","数据划分","划分","split","data split" -> "split";
                case "实验方法","方法","模型","method","model" -> "method";
                case "指标","评价指标","评测指标","metric","metrics" -> "metric";
                default -> "limitations";
            };
            String value=label.group(2).strip();
            if(!value.isEmpty() && !UNSPECIFIED.matcher(value).matches())fields.put(key,value);
            return fields;
        }
        if(LIMIT.matcher(line).find())return Map.of("limitations",line);
        var task=TASK.matcher(line);if(task.find())fields.put("task",task.group());
        var dataset=DATASET.matcher(line);var named=DATA_NAME.matcher(line);
        if(dataset.find())fields.put("dataset",dataset.group());
        else if(named.find())fields.put("dataset",named.group(1));
        var split=SPLIT.matcher(line);
        if(split.find()) {
            String first=split.group();
            fields.put("split",split.find()?line:first);
        }
        var method=METHOD.matcher(line);
        if(method.find())fields.put("method",method.group(2)!=null?method.group(2):method.group());
        if(METRIC.matcher(line).find() && line.chars().anyMatch(Character::isDigit))fields.put("metric",line);
        return fields;
    }
}
