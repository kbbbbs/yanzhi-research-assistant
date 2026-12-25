package com.cupk.research.core;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Narrow acceptance path for a delimited table that survives as a single original
 * text block. Never infer a cell from a visually nearby number or an OCR grid.
 */
final class TableObservation {
    private TableObservation() {}
    private static final Pattern IDENTIFIER=Pattern.compile("(?i)(?:\\btable|表)\\s*([0-9]+)(?![a-z0-9]|[.-][0-9])");
    private static final Pattern NUMBER=Pattern.compile("[-+−]?\\d+(?:\\.\\d+)?");
    private static final Pattern SEP=Pattern.compile("\\s*(?:\\||\\t)\\s*");
    record Cell(int line, BigDecimal value,String unit) {}

    static boolean tableMatches(String text,String requested) {
        if(requested.isEmpty())return true;
        var id=IDENTIFIER.matcher(text);
        return id.find() && id.group(1).equals(requested) && !id.find();
    }

    static Optional<Cell> align(List<String> lines,Map<?,?> conditions) {
        String number=get(conditions,"tableNumber"), dataset=get(conditions,"dataset");
        String metric=get(conditions,"metric"), unit=get(conditions,"unit");
        if(number.isEmpty() || dataset.isEmpty() || metric.isEmpty() || unit.isEmpty()
                || lines.size()<3 || !tableMatches(lines.getFirst(),number))return Optional.empty();
        var configuration=new LinkedHashMap<String,String>();
        for(String pair:get(conditions,"configuration").split("[,，;；]",-1)) {
            String[] item=pair.split("=",-1);
            if(item.length!=2 || item[1].isBlank() || item[0].isBlank()
                    || configuration.putIfAbsent(item[0].strip(),item[1].strip())!=null)return Optional.empty();
        }
        String[] columns=SEP.split(lines.get(1),-1);
        if(columns.length<2 || columns.length!=configuration.size()+1
                || new HashSet<>(Arrays.asList(columns)).size()!=columns.length)return Optional.empty();
        int value=-1;
        for(int col=0;col<columns.length;col++) {
            if(columns[col].equals(metric+" ("+unit+")") || columns[col].equals(metric+" ["+unit+"]")) {
                if(value>=0)return Optional.empty();
                value=col;
            } else if(!configuration.containsKey(columns[col]))return Optional.empty();
        }
        if(value<0)return Optional.empty();
        Cell selected=null;
        for(int i=2;i<lines.size();i++) {
            String[] row=SEP.split(lines.get(i),-1);
            if(row.length!=columns.length || !NUMBER.matcher(row[value]).matches())return Optional.empty();
            boolean match=true;
            for(int k=0;k<row.length;k++) {
                if(row[k].isBlank())return Optional.empty();
                if(k!=value && !row[k].equals(configuration.get(columns[k])))match=false;
            }
            if(match) {
                if(selected!=null)return Optional.empty();
                selected=new Cell(i,new BigDecimal(row[value].replace('−','-')),unit);
            }
        }
        return Optional.ofNullable(selected);
    }

    private static String get(Map<?,?> c,String field){return Objects.toString(c.get(field),"").strip();}
}
