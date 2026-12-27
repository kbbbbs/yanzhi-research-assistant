package com.cupk.research.documents;

import java.util.*;
import java.util.regex.Pattern;

/** Physical PDF lines are immutable. Only the text sent for translation is reflowed. */
final class DocumentTranslationPlan {
    static final int ALIGNMENT_VERSION=2;
    private static final int MAX_LINES=8, MAX_CHARS=800;
    private static final Pattern VALUE_LINE=Pattern.compile("\\d+(?:\\.\\d+)?[.。]");
    private static final Pattern VALUE_PREFIX=Pattern.compile("(?i).*(?:\\bdimension(?: of)?|\\bsize of|\\bvalue of|维度为)$");
    private static final Pattern FOOTNOTE=Pattern.compile("^(\\d{1,2})[A-Z][a-z]+\\h");
    private static final Pattern DIAGRAM_LABEL=Pattern.compile("[A-Za-z]+-[A-Za-z]+\\h+[A-Za-z]+\\d+");
    private static final Pattern STOP=Pattern.compile("[.!?。！？:：][”’\"')\\]]*$");
    private static final Pattern START=Pattern.compile("^(?:[•●▪‣◦]|[-*+]\\s|\\d+[.)]\\s|#{1,6}\\s)");
    private static final Pattern SYMBOLS=Pattern.compile("[\\d\\s.,%‰×/·+−–—*:()\\[\\]{}^≈=√±<>≤≥-]+");
    private static final Pattern EQUATION=Pattern.compile("(?i)(?:O\\(.+\\)|[a-z0-9_(),+./-]{1,48}\\s*=\\s*[^\\s]+(?:\\s*[-+*/√−×·]\\s*\\S+)*[.,]?)");
    private static final Pattern DEFINITION=Pattern.compile(
            "[A-Za-z_]\\w*(?:\\([\\w,\\h]+\\))?\\h*=\\h*(?:[A-Za-z_]\\w*\\([\\w,\\h.()*/·×√+−-]*)?");
    private static final Pattern FRAGMENT=Pattern.compile("\\)*[a-zA-Zα-ω]");
    private static final Pattern MATH_CALL=Pattern.compile("[·×+*/−-]?\\h*(?:min|max|sqrt|log|exp|sin|cos)\\([\\p{L}_\\d.+*/(),·×−\\h-]+\\)");
    private static final Pattern BIB_ENTRY=Pattern.compile(
            "[\\p{Lu}][\\p{L}’'-]+(?: (?:&|and) [\\p{Lu}][\\p{L}’'-]+)? e[tl] al\\. \\(\\d{4}[a-z]?\\) \\[[\\d, ]+]");
    private static final Pattern EMAIL=Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");
    private static final Pattern CITATION_LINE=Pattern.compile("^\\[\\d+(?:[,;–—\\-\\s]+\\d+)*\\s*][.,;:)]*$");

    record Group(List<String> ids, int page, String source, String preservedReason, boolean withinLiteral) {
        String input() { return source.replaceAll("\\h*\\n\\h*"," "); }
        Map<String,Object> coordinates() {
            var result=new LinkedHashMap<String,Object>();
            result.put("page",page);
            if(ids.size()==1)result.put("blockId",ids.getFirst());
            else result.put("sourceBlockIds",ids);
            return result;
        }
    }
    private record Box(double left,double top,double right,double bottom) {
        double width(){return right-left;}
        double height(){return bottom-top;}
        static Box parse(Object raw){
            if(!(raw instanceof List<?> a) || a.size()!=4 || !a.stream().allMatch(Number.class::isInstance))return null;
            var box=new Box(((Number)a.get(0)).doubleValue(),((Number)a.get(1)).doubleValue(),
                    ((Number)a.get(2)).doubleValue(),((Number)a.get(3)).doubleValue());
            return box.left>=0 && box.top>=0 && box.right<=1 && box.bottom<=1 && box.width()>0 && box.height()>0?box:null;
        }
    }
    private record Line(String id,int page,String type,Object section,String text,Box box,String reason,boolean withinLiteral,Box preceding) {
        boolean joins(Line next){
            if(box==null || next.box==null || page!=next.page || !Objects.equals(section,next.section)
                    || reason!=null || next.reason!=null || !next.type.equals("paragraph")
                    || !(type.equals("paragraph") || type.equals("caption") || type.equals("table_caption"))
                    || STOP.matcher(text.stripTrailing()).find() || START.matcher(next.text.stripLeading()).find())return false;
            // Do not combine columns, superscripts, table cells, or a new indented paragraph.
            if(next.box.top>=0.8 && FOOTNOTE.matcher(next.text).find())return false;
            double gap=next.box.top-box.top;
            double h=Math.max(box.height(),next.box.height());
            double indent=box.left-next.box.left;
            boolean inset=indent>0 && indent<0.15 && box.width()>0.24
                    && (Math.abs(box.right-next.box.right)<0.02 || next.box.width()<0.15);
            // The extractor may start a new sentence halfway across a physical row.
            // Require both halves to span the next full line, never a column alone.
            if(preceding!=null && next.box.width()>=0.55 && box.width()>0.24
                    && Math.abs(preceding.top-box.top)<0.35*h
                    && Math.abs(preceding.right-box.left)<0.025
                    && Math.abs(preceding.left-next.box.left)<0.02
                    && Math.abs(box.right-next.box.right)<0.02)inset=true;
            if(gap<0.65*h || gap>2.46*h || gap>0.04 || (!inset && Math.abs(indent)>0.03)
                    || box.width()<0.18 || next.box.left>box.right)return false;
            if(CITATION_LINE.matcher(next.text.strip()).matches() || VALUE_LINE.matcher(next.text.strip()).matches())return true;
            return text.codePoints().filter(Character::isLetter).limit(5).count()>=5
                    && next.text.codePoints().anyMatch(Character::isLetter);
        }
    }

    static List<Group> build(List<Map<String,Object>> blocks) {
        var literals=new ProtectedTranslation.BlockLiterals();
        var seen=new HashSet<String>();
        var groups=new ArrayList<Group>();
        var lines=new ArrayList<Line>();
        var pending=new ArrayList<Line>();
        int size=0;
        Line previous=null;
        var gridRows=new HashMap<Integer,Integer>();
        var equations=new HashMap<Integer,NavigableSet<Double>>();
        for(var block:blocks){
            if(block.get("bbox")!=null && block.get("page") instanceof Number p
                    && Objects.toString(block.get("text"),"").matches("\\S{1,24}"))
                gridRows.merge(p.intValue(),1,Integer::sum);
            if(block.get("page") instanceof Number p && DEFINITION.matcher(Objects.toString(block.get("text"),"").strip()).matches()){
                var bounds=Box.parse(block.get("bbox"));
                if(bounds!=null)equations.computeIfAbsent(p.intValue(),ignored->new TreeSet<>()).add(bounds.top);
            }
        }
        for(var block:blocks){
            String text=Objects.toString(block.get("text"),"");
            if(text.isBlank()){
                flush(groups,pending);size=0;previous=null;
                continue;
            }
            String id=Objects.toString(block.get("id"),"");
            if(id.isBlank() || !seen.add(id) || !(block.get("page") instanceof Number page) || page.intValue()<1)
                throw new IllegalArgumentException("译文来源位置缺失或重复，请重新解析原文");
            String type=Objects.toString(block.get("type"),"paragraph");
            Box box=Box.parse(block.get("bbox"));
            boolean inFence=literals.continues(), keep=literals.keep(text);
            String reason=!inFence && CITATION_LINE.matcher(text.strip()).matches()?null:
                    keep?"LITERAL":preserve(type,text.strip());
            if(reason==null && box!=null && type.equals("paragraph")){
                // PDF text extraction can emit detached subscripts, numerators and closing delimiters.
                var rows=equations.get(page.intValue());
                if(FRAGMENT.matcher(text.strip()).matches() || (box.width()<0.07 && text.matches("[a-zA-Z0-9_]{1,6}")
                        && rows!=null && !rows.subSet(box.top-0.02,true,box.top+0.02,true).isEmpty()))
                    reason="FORMULA";
            }
            if(reason==null && gridRows.getOrDefault(page.intValue(),0)>=25 && block.get("bbox")!=null
                    && (box==null || box.width()<0.105) && text.matches("\\S{1,24}") && type.equals("paragraph"))
                reason="LAYOUT";
            if(reason==null && gridRows.getOrDefault(page.intValue(),0)>=25 && box!=null
                    && type.equals("heading") && DIAGRAM_LABEL.matcher(text).matches())reason="LAYOUT";
            Object section=block.get("sectionId");
            boolean same=previous!=null && previous.page==page.intValue() && Objects.equals(previous.section,section)
                    && previous.type.equals("paragraph") && previous.reason==null;
            Box preceding=same && STOP.matcher(previous.text.strip()).find()?previous.box:null;
            if(same && "FORMULA".equals(reason) && VALUE_LINE.matcher(text.strip()).matches()
                    && VALUE_PREFIX.matcher(previous.text.strip()).matches() && !pending.isEmpty()
                    && pending.size()<MAX_LINES && size+1+text.length()<=MAX_CHARS
                    && previous.joins(new Line(id,page.intValue(),type,section,text,box,null,false,preceding)))reason=null;
            var line=new Line(id,page.intValue(),type,section,text,box,reason,literals.continues(),preceding);
            lines.add(line);
            previous=line;
            if(!pending.isEmpty() && (pending.size()>=MAX_LINES || size+1+text.length()>MAX_CHARS
                    || !pending.getLast().joins(line))){
                flush(groups,pending);size=0;
            }
            pending.add(line);
            size+=text.length()+1;
        }
        if(literals.continues())throw new IllegalArgumentException("原文的代码块或公式未闭合，请先核对解析结果");
        flush(groups,pending);
        if(groups.isEmpty())throw new IllegalArgumentException("原文没有可翻译内容");
        reviewLayout(lines,groups);
        return groups;
    }

    // A radical inside an English word, or a displaced denominator below a radical,
    // is evidence the PDF extraction order is unsafe. Retain the original block order.
    private static final Pattern BROKEN_WORD=Pattern.compile("[A-Za-z]-?√[A-Za-z]");
    private static final Pattern DETACHED_ROOT=Pattern.compile("√\\d+[.,;:]?(?:\\h|$)");
    private static final Pattern NOTE_CALL=Pattern.compile("\\b[A-Z]{2,8}\\h+(\\d{1,2})[.]$");

    // PDF text loses the baseline distinction between x to a negative power and x minus a value.
    // Never manufacture a minus operation, a subscript or an exponent when the geometry is lost.
    private static final Pattern FLAT_POWER=Pattern.compile("\\p{L}[−-]\\d+\\.\\d+");
    private static final Pattern POWER_FRAGMENT=Pattern.compile("[\\p{L}_]+[−-]\\d+\\.\\d+[\\p{L}_]+");
    private static final Pattern NUMBER_TAG=Pattern.compile("\\(\\d+[a-z]?\\)");
    private static final Pattern SHORT_SYMBOL=Pattern.compile("[a-z][a-z_]{0,11}");
    private static boolean uncertainPower(List<Group> groups,int i){
        var g=groups.get(i);
        String text=g.input().strip();
        if(POWER_FRAGMENT.matcher(text).matches())return true;
        if(!text.contains("=") || !FLAT_POWER.matcher(text).find())return false;
        if(i+2<groups.size()){
            var tag=groups.get(i+1);
            var symbol=groups.get(i+2);
            if(Objects.equals(g.page,tag.page) && Objects.equals(g.page,symbol.page)
                    && NUMBER_TAG.matcher(tag.input().strip()).matches() && symbol.preservedReason==null
                    && SHORT_SYMBOL.matcher(symbol.input().strip()).matches())
                groups.set(i+2,new Group(symbol.ids,symbol.page,symbol.source,"REVIEW_LAYOUT",false));
        }
        return true;
    }

    private static void reviewLayout(List<Line> lines,List<Group> groups){
        var review=new HashSet<String>();
        var notes=new HashSet<String>();
        for(int i=0;i<lines.size();i++){
            var anchor=lines.get(i);
            if(anchor.box==null || !anchor.type.equals("paragraph") || anchor.reason!=null)continue;
            var foot=FOOTNOTE.matcher(anchor.text);
            if(anchor.box.top>=0.8 && foot.find())
                notes.add(anchor.page+":"+foot.group(1));
            if(!anchor.text.contains("√"))continue;
            int from=Math.max(0,i-MAX_LINES),to=Math.min(lines.size(),i+MAX_LINES+1);
            var local=new ArrayList<Line>();
            for(int j=from;j<to;j++){
                var row=lines.get(j);
                if(row.page==anchor.page && Objects.equals(row.section,anchor.section) && row.box!=null
                        && "paragraph".equals(row.type) && row.reason==null)local.add(row);
            }
            Box root=anchor.box;
            double h=root.height();
            if(!BROKEN_WORD.matcher(anchor.text).find() && !(DETACHED_ROOT.matcher(anchor.text).find()
                    && local.stream().anyMatch(r->r.box.width()<0.06 && r.box.top>root.top
                    && r.box.top-root.top<2*h && r.text.matches("\\p{L}{1,5}")
                    && r.box.left>=root.left && r.box.left<root.right)))continue;
            double left=root.left,right=root.right;
            for(var row:local){
                if(Math.abs(row.box.top-root.top) < 0.55*h
                        && row.box.left<=root.right+0.025 && row.box.right>=root.left-0.025){
                    left=Math.min(left,row.box.left);
                    right=Math.max(right,row.box.right);
                }
            }
            for(var row:local){
                double gap=(row.box.top-root.top)/h;
                if(gap < -1.85 || gap>3.25 || row.box.left>=right || row.box.right<=left)continue;
                if(gap < -0.55 && STOP.matcher(row.text.strip()).find())continue;
                review.add(row.id);
            }
        }
        for(int i=0;i<groups.size();i++){
            Group g=groups.get(i);
            if(g.preservedReason!=null)continue;
            var note=NOTE_CALL.matcher(g.input());
            if(uncertainPower(groups,i) || g.ids.stream().anyMatch(review::contains) || (note.find() && notes.contains(g.page+":"+note.group(1))))
                groups.set(i,new Group(g.ids,g.page,g.source,"REVIEW_LAYOUT",false));
        }
    }

    private static String preserve(String type,String value){
        if(type.equals("reference") || BIB_ENTRY.matcher(value).matches())return "REFERENCE";
        if(EMAIL.matcher(value).matches())return "IDENTIFIER";
        if(SYMBOLS.matcher(value).matches() || EQUATION.matcher(value).matches() || MATH_CALL.matcher(value).matches()
                || DEFINITION.matcher(value).matches())return "FORMULA";
        return null;
    }

    private static void flush(List<Group> groups,List<Line> pending){
        if(pending.isEmpty())return;
        var first=pending.getFirst();
        String reason=first.reason;
        groups.add(new Group(pending.stream().map(Line::id).toList(),first.page,
                String.join("\n",pending.stream().map(Line::text).toList()),reason,first.withinLiteral));
        pending.clear();
    }
}
