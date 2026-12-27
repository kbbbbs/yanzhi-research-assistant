package com.cupk.research.core;

import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import static com.cupk.research.core.VerificationProblem.*;
import static com.cupk.research.core.ResearchOperations.*;

/** Only server-held PDF blocks and the worker's actual plotted pairs can establish a chart citation. */
public final class ChartBinding {
    private ChartBinding() {}

    public static void validate(Map<String,Object> source,Map<String,Object> spec) {
        only(source,"versionId","parseRevision","page","tableNumber","dataset","model","filters","split","xColumn","yColumn","unit","confirmed");
        for(String k:List.of("versionId","tableNumber","dataset","model","filters","split","xColumn","yColumn","unit")){
            String value=required(source,k);
            if(!value.equals(value.strip()) || value.length()>300 || value.chars().anyMatch(Character::isISOControl))
                throw invalid("来源字段格式错误，请检查 "+k);
        }
        positive(source,"page");positive(source,"parseRevision");
        if(!Boolean.TRUE.equals(source.get("confirmed")))throw invalid("请核对原表及每个数据点后再生成");
        if(!source.get("xColumn").equals(spec.get("x")) || !List.of(source.get("yColumn")).equals(spec.get("y"))
                || !source.get("unit").equals(spec.get("yUnit")))
            throw invalid("原表列或单位与绘图设置不一致，请选择一列指标");
    }

    public static Map<String,Object> paper(ResearchStore store,String project,Map<String,Object> source) {
        var paper=store.get(project,"paper",required(source,"versionId"));
        if(Boolean.TRUE.equals(paper.get("archived")) || !Set.of("READY","PARTIAL").contains(paper.getOrDefault("status",""))
                || !Objects.equals(paper.get("parseRevision"),source.get("parseRevision")))
            throw new VerificationProblem(409,"CHART_STALE","原文已归档或解析修订改变，请重新核对原表");
        if(paper.get("pageCount") instanceof Number n && positive(source,"page")>n.intValue())
            throw invalid("原表页码超出原件页数");
        return paper;
    }

    static List<List<String>> pairs(Map<String,Object> summary) {
        var pairs=new ArrayList<List<String>>();
        if(summary.get("plotPoints") instanceof List<?> items && items.size()<=100)
            for(Object item:items) {
                if(!(item instanceof List<?> pair) || pair.size()!=2 || !(pair.get(0) instanceof String x)
                        || !(pair.get(1) instanceof String y) || x.isBlank() || y.isBlank())return List.of();
                pairs.add(List.of(x,y));
            }
        return pairs;
    }

    public static Map<String,Object> evaluate(Map<String,Object> paper,Map<String,Object> source,Map<String,Object> summary) {
        var points=pairs(summary);
        var proof=points.isEmpty()?Map.<String,Object>of("verified",false,"reason","数据缺失或行数超出逐点核验范围，请人工核实并重新生成。"):
                ChartTableProof.verify(paper,source,points);
        var out=new LinkedHashMap<String,Object>();
        out.put("source",source);
        out.put("paperSha256",required(paper,"sha256"));
        out.put("tableRows",proof.getOrDefault("rows",List.of()));
        boolean ok=Boolean.TRUE.equals(proof.get("verified"));
        out.put("verificationStatus",ok?"VERIFIED":"REVIEW_REQUIRED");
        out.put("adoptable",ok);
        out.put("verificationNote",ok?"已逐点核对原表行列与模型条件。仅代表原表重绘。":
                Objects.toString(proof.get("reason"),"原表无法自动对齐，请人工复核。"));
        out.put("caption",ok?required(proof,"caption"):"原表重绘（待核） · "+out.get("verificationNote"));
        return out;
    }

    public static String hash(Path path) throws IOException {
        try(var in=Files.newInputStream(path)){
            var digest=MessageDigest.getInstance("SHA-256");
            byte[] buf=new byte[16384];int n;
            while((n=in.read(buf))!=-1)digest.update(buf,0,n);
            return HexFormat.of().formatHex(digest.digest());
        } catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }

    /** Called on insertion and again on current-draft reads, preflight, copy and download. */
    static Map<String,Object> line(ResearchStore store,FrozenSources frozen,String project,Map<String,Object> draft,
                                   String chartId,int revision) {
        var chart=store.get(project,"artifact",chartId);
        if(!"chart".equals(chart.get("type")) || !Boolean.TRUE.equals(chart.get("adoptable"))
                || !"VERIFIED".equals(chart.get("verificationStatus")))
            throw invalid("此图未通过原表核对，请先修正取数");
        if(positive(chart,"revision")!=revision)throw stale();
        var data=map(chart,"data");
        var source=map(data,"source");
        validate(source,map(data,"spec"));
        String version=required(source,"versionId");
        var paper=paper(store,project,source);
        if(draft.containsKey("planId")){
            var plan=store.get(project,"verification_plan",required(draft,"planId"));
            var pin=rows(plan,"versions").stream().filter(p->version.equals(p.get("versionId")))
                    .findFirst().orElseThrow(()->invalid("来源原件不在此稿件的核验范围内"));
            if(!Objects.equals(draft.get("scopeId"),plan.get("scopeId")))throw stale();
            paper=frozen.pinned(project,plan,pin);
        } else if(!stringList(draft.get("questionVersions")).contains(version)){
            throw invalid("请使用包含当前文献版本的稿件");
        }
        var proof=evaluate(paper,source,data);
        if(!Boolean.TRUE.equals(proof.get("adoptable")) || !data.entrySet().containsAll(proof.entrySet())
                || !Objects.equals(proof.get("caption"),chart.get("content")))throw stale();
        try {
            if(!hash(store.file(project,required(chart,"imageFileRef"))).equals(data.get("figureSha256"))
                    || !hash(store.file(project,required(data,"inputFileRef"))).equals(data.get("sourceSha256")))throw stale();
        } catch(IOException e){throw stale();}
        String scope=required(draft,"scopeId");
        var evidence=new ArrayList<Map<String,Object>>();
        var ids=new ArrayList<String>();
        for(var row:rows(proof,"tableRows")){
            var cell=Map.of("table",source.get("tableNumber"),"row",row.get("tableRow").toString(),
                    "column",source.get("yColumn"),"configuration",row.get("group")+" / "+source.get("xColumn")+"="+row.get("x"),
                    "unit",source.get("unit"),"rawValue",row.get("y"));
            var anchor=Map.of("versionId",version,"parseRev",source.get("parseRevision"),"page",row.get("page"),
                    "blockId",row.get("blockId"),"start",row.get("start"),"end",row.get("end"),"cell",cell);
            String id=VerificationEngine.key(scope,chartId,frozen.digest(anchor));
            ids.add(id);
            evidence.add(Map.of("evidenceId",id,"anchor",anchor,"quote",row.get("quote"),"scopeId",scope,
                    "workId",paper.getOrDefault("workId",version),"direction","FOR","title",paper.getOrDefault("title",version)));
        }
        var figure=Map.of("chartId",chartId,"chartRev",revision,"imageFileRef",required(chart,"imageFileRef"),
                "source",source,"dataSha256",data.get("sourceSha256"),"figureSha256",data.get("figureSha256"),
                "spec",map(data,"spec"));
        return new LinkedHashMap<>(Map.of("text",proof.get("caption"),"kind","CAPTION","status","VERIFIED",
                "figure",figure,"evidenceIds",ids,"sources",evidence,
                "selected",Map.of("chartId",chartId,"chartRev",revision)));
    }

    static String inline(ResearchStore store,String project,Map<String,Object> figure) {
        if(figure.isEmpty())return "";
        try {
            Path png=store.file(project,required(figure,"imageFileRef"));
            if(Files.size(png)>25L*1024*1024 || !hash(png).equals(figure.get("figureSha256")))throw stale();
            return "![原表重绘 "+required(figure,"chartId")+" · v"+positive(figure,"chartRev")
                    +"](data:image/png;base64,"+Base64.getEncoder().encodeToString(Files.readAllBytes(png))+")\n\n";
        } catch(IOException e){throw stale();}
    }
}
