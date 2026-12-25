package com.cupk.research.core;

import java.util.*;

public final class VerificationProblem extends RuntimeException {
    private final int status;
    private final String code;
    private final Map<String,Object> details;

    public Map<String,Object> details() { return details; }

    VerificationProblem(int status, String code, String message) {
        this(status,code,message,Map.of());
    }

    VerificationProblem(int status,String code,String message,Map<String,Object> details) {
        super(message);
        this.details=Map.copyOf(details);
        this.status=status;
        this.code=code;
    }

    public int status() { return status; }
    public String code() { return code; }
    public static VerificationProblem invalid(String message) {
        return new VerificationProblem(422,"INVALID_INPUT",message);
    }
    public static VerificationProblem stale() {
        return new VerificationProblem(409,"PLAN_STALE","命题、计划或文献已变更，请重新预览核验范围");
    }

    static String required(Map<String,Object> m,String key) {
        if (!(m.get(key) instanceof String s) || s.isBlank()) throw invalid("请填写 " + key);
        return s;
    }

    static int nonnegative(Map<String,Object> m,String key) {
        if (!(m.get(key) instanceof Integer n) || n < 0) throw invalid("无效整数 " + key);
        return n;
    }

    static int positive(Map<String,Object> m,String key) {
        int n=nonnegative(m,key);
        if (n==0) throw invalid(key + " 须大于 0");
        return n;
    }

    static void only(Map<String,Object> m,String... keys) {
        if (!Set.of(keys).containsAll(m.keySet())) throw invalid("提交含不支持的字段");
    }

    @SuppressWarnings("unchecked")
    static List<Map<String,Object>> rows(Map<String,Object> m,String key) {
        if (!(m.get(key) instanceof List<?> items) || !items.stream().allMatch(Map.class::isInstance))
            throw invalid("请提交对象数组 " + key);
        return (List<Map<String,Object>>)items;
    }
}
