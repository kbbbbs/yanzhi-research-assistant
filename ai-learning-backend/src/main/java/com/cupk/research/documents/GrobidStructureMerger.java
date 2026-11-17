package com.cupk.research.documents;

import java.util.*;

/** Maps TEI elements onto the original page coordinate system used by the reader. */
final class GrobidStructureMerger {
    @SuppressWarnings("unchecked")
    static Map<String,Object> merge(String paper,int revision,Map<String,Object> fallback,
                                    List<Map<String,Object>> pages,Map<String,Object> extracted) {
        var result=new LinkedHashMap<>(fallback);
        var blocks=new ArrayList<Map<String,Object>>();var sections=new ArrayList<Map<String,Object>>();
        Map<Integer,String> parents=new HashMap<>();String sectionId="";
        var elements=(List<Map<String,Object>>)extracted.getOrDefault("elements",List.of());
        for(var source:elements) {
            String content=Objects.toString(source.get("text"),"");if(content.isBlank())continue;
            var block=new LinkedHashMap<String,Object>();
            String id="b-"+ScholarlyStructureParser.digest(paper+":"+revision+":tei:"+blocks.size()+":"+content).substring(0,20);
            block.put("id",id);block.put("text",content);block.put("type",source.get("type"));block.put("sourceMethod","GROBID");
            locate(block,source,pages,(List<Map<String,Object>>)fallback.get("blocks"));
            if(!block.containsKey("page"))continue;
            if("heading".equals(source.get("type"))) {
                int level=((Number)source.get("level")).intValue();sectionId="s-"+id.substring(2);
                var section=new LinkedHashMap<String,Object>();section.put("id",sectionId);section.put("title",content);section.put("page",block.get("page"));
                section.put("blockId",id);section.put("level",level);section.put("levelBasis",source.get("levelBasis"));
                if(level>1 && parents.containsKey(level-1))section.put("parentId",parents.get(level-1));
                parents.put(level,sectionId);sections.add(section);
            }
            block.put("sectionId",sectionId);blocks.add(block);
        }
        if(!blocks.isEmpty()) {result.put("blocks",blocks);result.put("sections",sections);result.put("structureMethod","GROBID_SOURCE_COORDINATES");}
        else blocks=new ArrayList<>((List<Map<String,Object>>)fallback.get("blocks"));
        var references=new ArrayList<Map<String,Object>>();
        for(var ref:(List<Map<String,Object>>)extracted.getOrDefault("references",List.of())) {
            var target=new LinkedHashMap<>(ref);target.put("targetReferenceId",ref.get("id"));locate(target,ref,pages,(List<Map<String,Object>>)fallback.get("blocks"));
            if(target.get("page")!=null) {
                String blockId="b-"+ScholarlyStructureParser.digest(paper+":"+revision+":ref:"+ref.get("id")).substring(0,20);
                target.put("blockId",blockId);var block=new LinkedHashMap<String,Object>(target);
                block.put("id",blockId);block.put("type","reference");block.put("text",ref.get("raw"));block.put("sectionId","");blocks.add(block);
            }
            references.add(target);
        }
        if(!references.isEmpty())result.put("references",references);
        var markers=new ArrayList<Map<String,Object>>();
        for(var source:(List<Map<String,Object>>)extracted.getOrDefault("citationMarkers",List.of())) {
            var marker=new LinkedHashMap<>(source);locate(marker,source,pages,blocks);
            marker.put("targetReferenceId",source.get("target"));marker.put("referenceId",source.get("target"));
            String display=Objects.toString(source.get("text"),"");marker.put("label",display.replaceAll("^\\[|]$",""));
            var containing=containing(blocks,marker);
            if(containing!=null)marker.put("blockId",containing.get("id"));
            if(marker.get("page")!=null)markers.add(marker);
        }
        if(!markers.isEmpty())result.put("citationMarkers",markers);
        result.put("blocks",blocks);return result;
    }

    private static void locate(Map<String,Object> target,Map<String,Object> source,List<Map<String,Object>> pages,List<Map<String,Object>> fallback) {
        String coords=Objects.toString(source.get("coords"),"");
        try {
            var regions=new ArrayList<Map<String,Object>>();
            for(String region:coords.split(";")) {
                String[] parts=region.split(",");if(parts.length<5)continue;
                int page=Integer.parseInt(parts[0]);var dimensions=pages.stream().filter(p->Integer.valueOf(page).equals(p.get("page"))).findFirst().orElse(Map.of());
                double width=((Number)dimensions.getOrDefault("width",0)).doubleValue(),height=((Number)dimensions.getOrDefault("height",0)).doubleValue();
                target.putIfAbsent("page",page);
                if(width<=0||height<=0)continue;
                double x=Double.parseDouble(parts[1]),y=Double.parseDouble(parts[2]),w=Double.parseDouble(parts[3]),h=Double.parseDouble(parts[4]);
                regions.add(Map.of("page",page,"bbox",List.of(clamp(x/width),clamp(y/height),clamp((x+w)/width),clamp((y+h)/height))));
            }
            if(!regions.isEmpty()) {
                target.put("regions",regions);
                double x0=1,y0=1,x1=0,y1=0;
                for(var region:regions) {
                    if(!Objects.equals(region.get("page"),target.get("page")))continue;
                    @SuppressWarnings("unchecked") var box=(List<Double>)region.get("bbox");
                    x0=Math.min(x0,box.get(0));y0=Math.min(y0,box.get(1));x1=Math.max(x1,box.get(2));y1=Math.max(y1,box.get(3));
                }
                target.put("bbox",List.of(x0,y0,x1,y1));return;
            }
        } catch(NumberFormatException ignored) { }
        String normalized=ScholarlyStructureParser.normalized(Objects.toString(source.getOrDefault("text",source.getOrDefault("raw","")),""));
        for(var block:fallback) {
            String raw=ScholarlyStructureParser.normalized(Objects.toString(block.get("text"),""));
            if(normalized.length()>8 && raw.length()>8 && (normalized.contains(raw)||raw.contains(normalized))) {
                target.put("page",block.get("page"));target.put("blockId",block.get("id"));if(block.get("bbox")!=null)target.put("bbox",block.get("bbox"));return;
            }
        }
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> containing(List<Map<String,Object>> blocks,Map<String,Object> marker) {
        if(!(marker.get("bbox") instanceof List<?>))return null;
        var point=(List<Number>)marker.get("bbox");double x=(point.get(0).doubleValue()+point.get(2).doubleValue())/2,y=(point.get(1).doubleValue()+point.get(3).doubleValue())/2;
        for(var block:blocks) {
            if("reference".equals(block.get("type")))continue;
            var regions=(List<Map<String,Object>>)block.getOrDefault("regions",List.of(Map.of("page",block.get("page"),"bbox",block.getOrDefault("bbox",List.of()))));
            double x0=1,y0=1,x1=0,y1=0;boolean foundPage=false;
            for(var region:regions) {
                if(!Objects.equals(marker.get("page"),region.get("page")))continue;
                var box=(List<Number>)region.get("bbox");if(box.size()!=4)continue;
                if(x>=box.get(0).doubleValue()&&x<=box.get(2).doubleValue()&&y>=box.get(1).doubleValue()&&y<=box.get(3).doubleValue())return block;
                foundPage=true;x0=Math.min(x0,box.get(0).doubleValue());y0=Math.min(y0,box.get(1).doubleValue());x1=Math.max(x1,box.get(2).doubleValue());y1=Math.max(y1,box.get(3).doubleValue());
            }
            // GROBID paragraph boxes can explicitly omit inline citation glyphs. Use the same-page
            // paragraph envelope only when its source text also contains this exact citation marker.
            String label=Objects.toString(marker.get("text"),"");
            if(foundPage && !label.isBlank() && Objects.toString(block.get("text"),"").contains(label)
                    && x>=x0 && x<=x1 && y>=y0 && y<=y1)return block;
        }
        return null;
    }
    private static double clamp(double value) {return Math.max(0,Math.min(1,value));}
}
