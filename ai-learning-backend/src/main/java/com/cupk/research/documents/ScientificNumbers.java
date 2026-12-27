package com.cupk.research.documents;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Numeric-token equality accepts explicit small integer words without substring matching. */
final class ScientificNumbers {
    private static final List<String> SMALL=List.of("zero","one","two","three","four","five","six","seven","eight","nine","ten","eleven","twelve","thirteen","fourteen","fifteen","sixteen","seventeen","eighteen","nineteen","twenty");
    private static final String NUMERIC="[-+−]?(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?(?:[eE][-+−]?\\d+)?";
    private static final Pattern NUMBER=Pattern.compile(NUMERIC);
    private static final Pattern CHINESE=Pattern.compile("[零〇一二两三四五六七八九十百千万]+");
    private static final Pattern GPU_COUNT=Pattern.compile("(?i)(?<![a-z0-9.])("+NUMERIC+")\\s*(?:块|张|台|个)?\\s*(?:NVIDIA\\s+)?(?:[a-z]+\\d+[a-z0-9-]*\\s*)?(?:GPUs?|显卡)(?![a-z])");
    private static final Pattern GPU_MODEL=Pattern.compile("(?i)\\b([a-z]{1,3}\\d{2,4}(?:-[a-z0-9]+)?)\\s*(?:GPUs?|显卡|加速卡)");
    private static final Pattern QUANTITY=Pattern.compile("(?i)(?<![a-z0-9.])("+NUMERIC+")\\s*(seconds?|secs?|秒|minutes?|mins?|分钟|hours?|hrs?|小时|days?|天|steps?|步|epochs?|轮|%|％)");
    private static final Pattern BETA=Pattern.compile("(?i)(?:beta|β)\\s*_?\\s*([12])\\s*(?:=|:|为|是|uses?|equals?|is|of|equal\\s+to)\\s*("+NUMERIC+")");
    private static final Pattern LEARNING_RATE=Pattern.compile("(?i)(?:learning\\s*rate|学习率)\\s*(?:=|:|为|是|is|of)?\\s*("+NUMERIC+")");
    private ScientificNumbers() { }

    static boolean gpuConfiguration(String text) {
        return GPU_COUNT.matcher(text).find() && GPU_MODEL.matcher(text).find();
    }

    static boolean covered(String claim,String quote) {return unsupported(claim,quote).isEmpty();}
    static String integerLiteral(String source) {
        String normalized=normalizeNumbers(source.replaceAll("\\s+",""));
        return normalized.matches("\\d+")?new java.math.BigInteger(normalized).toString():"";
    }
    static Set<String> unsupported(String claim,String quote) {
        var unsupported=new TreeSet<>(values(claim));
        unsupported.removeAll(values(quote));
        return unsupported;
    }
    static Map<String,Set<String>> unsupportedRoles(String claim,String quote) {
        var unsupported=roles(claim);
        var supported=roles(quote);
        unsupported.forEach((role,values)->values.removeAll(supported.getOrDefault(role,Set.of())));
        unsupported.entrySet().removeIf(entry->entry.getValue().isEmpty());
        return unsupported;
    }
    private static String normalizeNumbers(String source) {
        String normalized=source.toLowerCase(Locale.ROOT);
        normalized=normalized.replaceAll("(?<![零〇一二两三四五六七八九十百千万])一一(?=对应|映射)","1对1");
        for(int i=0;i<SMALL.size();i++)normalized=normalized.replaceAll("\\b"+SMALL.get(i)+"\\b",String.valueOf(i));
        var chinese=CHINESE.matcher(normalized);var replaced=new StringBuilder();
        while(chinese.find())chinese.appendReplacement(replaced,String.valueOf(chineseInteger(chinese.group())));
        chinese.appendTail(replaced);
        return replaced.toString();
    }
    private static Set<String> values(String source) {
        var result=new HashSet<String>();var numbers=NUMBER.matcher(normalizeNumbers(source));
        while(numbers.find()) {
            try {result.add(canonical(numbers.group()));}
            catch(NumberFormatException invalid) {result.add(numbers.group());}
        }
        return result;
    }
    private static String canonical(String value) {
        return new BigDecimal(value.replace(",","").replace('−','-')).stripTrailingZeros().toPlainString();
    }
    private static Map<String,Set<String>> roles(String source) {
        String normalized=normalizeNumbers(source);
        var roles=new TreeMap<String,Set<String>>();
        var counts=GPU_COUNT.matcher(normalized);
        while(counts.find())addRole(roles,"GPU_COUNT",canonical(counts.group(1)));
        var hardware=GPU_MODEL.matcher(normalized);
        while(hardware.find())addRole(roles,"GPU_MODEL",hardware.group(1).toUpperCase(Locale.ROOT));
        var quantities=QUANTITY.matcher(normalized);
        while(quantities.find())addRole(roles,unit(quantities.group(2)),canonical(quantities.group(1)));
        var beta=BETA.matcher(normalized);
        while(beta.find())addRole(roles,"BETA_"+beta.group(1),canonical(beta.group(2)));
        var rate=LEARNING_RATE.matcher(normalized);
        while(rate.find())addRole(roles,"LEARNING_RATE",canonical(rate.group(1)));
        return roles;
    }
    private static void addRole(Map<String,Set<String>> roles,String role,String value) {
        roles.computeIfAbsent(role,ignored->new TreeSet<>()).add(value);
    }
    private static String unit(String source) {
        if(source.matches("(?i)seconds?|secs?|秒"))return "SECOND";
        if(source.matches("(?i)minutes?|mins?|分钟"))return "MINUTE";
        if(source.matches("(?i)hours?|hrs?|小时"))return "HOUR";
        if(source.matches("(?i)days?|天"))return "DAY";
        if(source.matches("(?i)steps?|步"))return "STEP";
        if(source.matches("(?i)epochs?|轮"))return "EPOCH";
        return "PERCENT";
    }
    private static long chineseInteger(String source) {
        long total=0,section=0,digit=0;
        String digits="零一二三四五六七八九";
        if(source.chars().noneMatch(symbol->"十百千万".indexOf(symbol)>=0)) {
            for(char symbol:source.toCharArray())total=total*10+(symbol=='两'?2:symbol=='〇'?0:digits.indexOf(symbol));
            return total;
        }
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
