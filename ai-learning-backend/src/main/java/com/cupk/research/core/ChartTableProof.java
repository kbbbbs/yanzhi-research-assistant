package com.cupk.research.core;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A conservative reader for the Image Transformer split-NLL table. No OCR or proximity-only matches. */
public final class ChartTableProof {
    private ChartTableProof() {}

    private static final Pattern CAPTION=Pattern.compile(
            "(?i)^Table\\s+([1-9]\\d*)[.:]\\s+Bits/dim on CIFAR-10 test and ImageNet validation sets\\.?$");
    private static final Pattern GROUP=Pattern.compile("(?i)Ours 1D local \\(8l,\\s*cat\\)");
    private static final List<String> HEADERS=List.of("Model Type","bsize","NLL","CIFAR-10","ImageNet","(Test)","(Validation)");
    private static final Pattern NUMBER=Pattern.compile("\\d+(?:\\.\\d+)?");
    private static final int SERIES_SIZE=4;

    public static Map<String,Object> verify(Map<String,Object> paper,Map<String,Object> source,List<List<String>> points) {
        if(paper==null || source==null || !matchesSelection(paper,source))
            return review("来源论文、数据集、模型配置、测试集、列名或单位不符。");
        if(points==null || points.size()!=SERIES_SIZE)
            return review("此配置须逐点核对完整的四个数据点。");
        int page=((Number)source.get("page")).intValue();
        String table=field(source,"tableNumber");
        List<Row> originals;
        try {
            originals=readRows(pageCells(paper,page),table);
        } catch(Unaligned ex) {
            return review("第 "+page+" 页表 "+table+" 的表头、配置或行列无法唯一定位，或原文仍需核实。");
        }
        var verified=new ArrayList<Map<String,Object>>();
        var seen=new HashSet<String>();
        for(var point:points) {
            int n=verified.size()+1;
            if(point==null || point.size()!=2 || !numeric(point.get(0)) || !numeric(point.get(1)))
                return review("第 "+n+" 个数据点缺值或数字无效。");
            Row row=originals.stream().filter(r->equalValue(r.x.text,point.get(0))).findFirst().orElse(null);
            if(row==null || !seen.add(row.x.text))
                return review("第 "+n+" 个数据点的 bsize 重复或与原表配置不符。");
            if(!equalValue(row.y.text,point.get(1)))
                return review("第 "+n+" 个数据点（bsize="+row.x.text+"）与所选配置不符，原表该行 NLL 为 "+row.y.text+" bits/dim。");
            verified.add(row.evidence(page));
        }
        return Map.of("verified",true,"reason","四个数据点均与所选原表行列一致。","rows",verified,
                "caption",caption(page,table,originals));
    }

    private static boolean matchesSelection(Map<String,Object> paper,Map<String,Object> source) {
        String filters=field(source,"filters").toLowerCase(Locale.ROOT).replaceAll("\\s+","")
                .replace('、',',').replace('，',',');
        return source.get("page") instanceof Number n && n.intValue()>0 && n.doubleValue()==n.intValue()
                && field(source,"tableNumber").matches("[1-9]\\d{0,8}")
                && "Image Transformer".equalsIgnoreCase(field(paper,"title"))
                && field(paper,"title").equalsIgnoreCase(field(source,"model"))
                && "CIFAR-10".equalsIgnoreCase(field(source,"dataset"))
                && "test".equalsIgnoreCase(field(source,"split"))
                && "bits/dim".equalsIgnoreCase(field(source,"unit"))
                && "bsize".equals(field(source,"xColumn")) && "NLL_bits_per_dim".equals(field(source,"yColumn"))
                && Set.of("8layers,1dlocalattention,categorical","8层,一维局部注意力,分类分布").contains(filters);
    }

    private record Cell(String id,String text,int start,double left,double top,double right,double bottom) {
        boolean sameColumn(Cell other) {return Math.abs(left-other.left)<.005;}
        boolean sameRow(Cell other) {return Math.abs(bottom-other.bottom)<.003 && top<other.bottom && bottom>other.top;}
        boolean below(Cell other) {return top>other.bottom && bottom-other.bottom<.025;}
    }

    private static List<Cell> pageCells(Map<String,Object> paper,int page) {
        if(paper.get("pages") instanceof List<?> pages) {
            int matchingPages=0;
            for(Object item:pages)if(item instanceof Map<?,?> p && onPage(p,page)) {
                require(!unreviewed(p) && "PDF_TEXT".equals(p.get("method")) && "TEXT_READY".equals(p.get("status")));
                matchingPages++;
            }
            require(matchingPages==1);
        }
        var cells=new ArrayList<Cell>();
        var ids=new HashSet<String>();
        if(paper.get("blocks") instanceof List<?> blocks)
            for(Object item:blocks)if(item instanceof Map<?,?> block && onPage(block,page)) {
                String id=field(block,"id"),raw=Objects.toString(block.get("text"),""),text=raw.strip();
                require(!id.isEmpty() && ids.add(id) && !text.isEmpty() && !unreviewed(block));
                require(block.get("bbox") instanceof List<?> box && box.size()==4 && box.stream().allMatch(Number.class::isInstance));
                var box=(List<?>)block.get("bbox");
                var b=box.stream().mapToDouble(v->((Number)v).doubleValue()).toArray();
                require(b[0]>=0 && b[0]<b[2] && b[2]<=1 && b[1]>=0 && b[1]<b[3] && b[3]<=1);
                cells.add(new Cell(id,text,raw.indexOf(text),b[0],b[1],b[2],b[3]));
            }
        return cells;
    }

    private static boolean onPage(Map<?,?> item,int page) {
        return item.get("page") instanceof Number n && n.doubleValue()==page;
    }
    private static boolean unreviewed(Map<?,?> item) {
        return Boolean.TRUE.equals(item.get("needsReview")) || "OCR_UNVERIFIED".equals(item.get("status"))
                || "DEEPSEEK_OCR".equals(item.get("method"));
    }

    private static List<Row> readRows(List<Cell> cells,String number) {
        int start=-1,groups=0;
        for(int i=0;i<cells.size();i++) {
            if(GROUP.matcher(cells.get(i).text).matches())groups++;
            var caption=CAPTION.matcher(cells.get(i).text);
            if(caption.matches() && number.equals(caption.group(1))) {
                require(start<0);
                start=i;
            }
        }
        require(start>=0 && groups==1);
        var title=cells.get(start);
        int h=start+1;
        while(h<cells.size() && !HEADERS.getFirst().equals(cells.get(h).text)) {
            Cell annotation=cells.get(h);
            require(h-start<=5 && !annotation.text.startsWith("Table ") && annotation.below(cells.get(h-1)));
            h++;
        }
        require(h+HEADERS.size()<=cells.size());
        for(int i=0;i<HEADERS.size();i++)require(HEADERS.get(i).equals(cells.get(h+i).text));
        Cell model=cells.get(h),size=cells.get(h+1),metric=cells.get(h+2);
        Cell cifar=cells.get(h+3),imagenet=cells.get(h+4),test=cells.get(h+5),validation=cells.get(h+6);
        require(model.top>cells.get(h-1).bottom && model.top-title.bottom<.1 && model.left>=title.left-.005 && validation.right<=title.right+.015
                && model.sameRow(size) && size.sameRow(metric) && model.right<size.left && size.right<cifar.left
                && cifar.below(metric) && cifar.sameRow(imagenet) && cifar.right<imagenet.left
                && metric.left>=cifar.left && metric.right<=imagenet.right
                && test.below(cifar) && test.sameRow(validation) && test.sameColumn(cifar)
                && validation.sameColumn(imagenet) && test.right<validation.left);

        // Only a blank model cell may inherit a label. Check every side-by-side
        // column, including the unused ImageNet cell, before advancing a row.
        var selected=new ArrayList<Row>();
        Cell group=null,previous=test;
        int index=h+HEADERS.size(),rowNumber=0;
        while(index<cells.size()) {
            Cell first=cells.get(index);
            if(first.sameColumn(model)) {
                require(first.below(previous) && first.right<size.left);
                if(!selected.isEmpty()) {
                    require(!GROUP.matcher(first.text).matches());
                    break;
                }
                group=first;
                index++;
            }
            require(group!=null && index+3<=cells.size());
            Cell x=cells.get(index++),y=cells.get(index++),z=cells.get(index++);
            require(x.below(previous) && x.sameRow(first) && x.sameRow(y) && x.sameRow(z) &&
                    x.sameColumn(size) && y.sameColumn(cifar) && z.sameColumn(imagenet)
                    && x.right<cifar.left && y.right<imagenet.left
                    && (numeric(z.text) || "-".equals(z.text)));
            rowNumber++;
            if(GROUP.matcher(group.text).matches()) {
                require(selected.size()<SERIES_SIZE && numeric(x.text) && numeric(y.text)
                        && (selected.isEmpty() || new BigDecimal(x.text).compareTo(new BigDecimal(previous.text))>0));
                selected.add(new Row(title,group,x,y,rowNumber));
            }
            previous=x;
        }
        require(selected.size()==SERIES_SIZE);
        return selected;
    }

    private record Row(Cell table,Cell group,Cell x,Cell y,int number) {
        Map<String,Object> evidence(int page) {
            return Map.ofEntries(Map.entry("blockId",y.id),Map.entry("quote",y.text),Map.entry("start",y.start),
                    Map.entry("end",y.start+y.text.length()),Map.entry("page",page),Map.entry("tableRow",number),
                    Map.entry("x",x.text),Map.entry("y",y.text),Map.entry("xBlockId",x.id),
                    Map.entry("groupBlockId",group.id),Map.entry("tableBlockId",table.id),Map.entry("group",group.text));
        }
    }

    private static String caption(int page,String table,List<Row> rows) {
        String x=rows.stream().map(r->r.x.text).collect(Collectors.joining("、"));
        String y=rows.stream().map(r->r.y.text).collect(Collectors.joining("、"));
        boolean down=true,up=true;
        for(int i=1;i<rows.size();i++) {
            int delta=new BigDecimal(rows.get(i).y.text).compareTo(new BigDecimal(rows.get(i-1).y.text));
            down&=delta<0;
            up&=delta>0;
        }
        return "据《Image Transformer》第 "+page+" 页表 "+table+" 原表重绘。8 层、一维局部注意力、分类分布条件下，记忆块大小（bsize）为 "
                +x+" 时，CIFAR-10 测试集 NLL 分别为 "+y+" bits/dim"+(down?"，逐点下降":up?"，逐点上升":"")+"（越低越好）。";
    }

    private static String field(Map<?,?> item,String key) {return Objects.toString(item.get(key),"").strip();}
    private static boolean numeric(String value) {return value!=null && value.length()<=40 && NUMBER.matcher(value).matches();}
    private static boolean equalValue(String a,String b) {return new BigDecimal(a).compareTo(new BigDecimal(b))==0;}
    private static Map<String,Object> review(String reason) {
        return Map.of("verified",false,"reason",reason+"请人工复核。","rows",List.of());
    }
    private static class Unaligned extends RuntimeException {}
    private static void require(boolean valid) {if(!valid)throw new Unaligned();}
}
