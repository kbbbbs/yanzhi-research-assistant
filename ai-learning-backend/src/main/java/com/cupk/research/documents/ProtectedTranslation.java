package com.cupk.research.documents;

import java.util.*;
import java.util.regex.Pattern;

/** Protects literal source spans and verifies that the model preserved every placeholder once. */
public final class ProtectedTranslation {
    private static final Pattern LITERALS = Pattern.compile(
            "```[\\s\\S]*?```|`[^`\\n]+`|\\$\\$[\\s\\S]*?\\$\\$|\\\\\\[[\\s\\S]*?\\\\\\]|\\\\\\([\\s\\S]*?\\\\\\)|(?<!\\$)\\$(?!\\$)[^$\\n]+\\$|\\[(?:\\d+[,;–—\\-\\s]*)+]",
            Pattern.MULTILINE);
    private ProtectedTranslation() { }
    public record Protected(String text, Map<String,String> literals) {
        public String restore(String translated) {
            if (translated == null || translated.isBlank()) throw new IllegalArgumentException("翻译未返回有效内容");
            String restored = translated;
            for (var literal : literals.entrySet()) {
                if (count(translated,literal.getKey()) != 1)
                    throw new IllegalArgumentException("翻译未完整保留公式、代码或引用，已保留原文供重试");
                restored = restored.replace(literal.getKey(),literal.getValue());
            }
            if (restored.contains("RSLITERAL_")) throw new IllegalArgumentException("翻译包含未知保护标记");
            return restored;
        }
    }
    public static Protected protect(String source) {
        var matcher = LITERALS.matcher(source);
        var literal = new LinkedHashMap<String,String>();
        var result = new StringBuilder();
        String nonce = UUID.randomUUID().toString().replace("-","").substring(0,8);
        while (matcher.find()) {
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
