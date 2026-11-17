package com.cupk.research.documents;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Numeric-token equality accepts explicit small integer words without substring matching. */
final class ScientificNumbers {
    private static final List<String> SMALL=List.of("zero","one","two","three","four","five","six","seven","eight","nine","ten","eleven","twelve","thirteen","fourteen","fifteen","sixteen","seventeen","eighteen","nineteen","twenty");
    private static final Pattern NUMBER=Pattern.compile("[-+]?\\d+(?:\\.\\d+)?(?:[eE][-+]?\\d+)?");
    private static final Pattern CHINESE=Pattern.compile("[零〇一二两三四五六七八九十百千万]+");
    private ScientificNumbers() { }

    static boolean covered(String claim,String quote) {return unsupported(claim,quote).isEmpty();}
    static Set<String> unsupported(String claim,String quote) {
        var unsupported=new TreeSet<>(values(claim));
        unsupported.removeAll(values(quote));
        return unsupported;
    }
    private static Set<String> values(String source) {
        String normalized=source.toLowerCase(Locale.ROOT);
        for(int i=0;i<SMALL.size();i++)normalized=normalized.replaceAll("\\b"+SMALL.get(i)+"\\b",String.valueOf(i));
        var chinese=CHINESE.matcher(normalized);var replaced=new StringBuilder();
        while(chinese.find())chinese.appendReplacement(replaced,String.valueOf(chineseInteger(chinese.group())));
        chinese.appendTail(replaced);
        var result=new HashSet<String>();var numbers=NUMBER.matcher(replaced);
        while(numbers.find()) {
            try {result.add(new BigDecimal(numbers.group()).stripTrailingZeros().toPlainString());}
            catch(NumberFormatException invalid) {result.add(numbers.group());}
        }
        return result;
    }
    private static long chineseInteger(String source) {
        long total=0,section=0,digit=0;
        String digits="零一二三四五六七八九";
        for(char symbol:source.toCharArray()) {
            if(symbol=='两')digit=2;
            else if(symbol=='〇')digit=0;
            else if(digits.indexOf(symbol)>=0)digit=digits.indexOf(symbol);
            else if(symbol=='万') {total+=(section+digit)*10000;section=0;digit=0;}
            else {long unit=symbol=='十'?10:symbol=='百'?100:1000;section+=(digit==0?1:digit)*unit;digit=0;}
        }
        return total+section+digit;
    }
}
