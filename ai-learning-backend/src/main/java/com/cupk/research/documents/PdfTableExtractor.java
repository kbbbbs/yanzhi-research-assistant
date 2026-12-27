package com.cupk.research.documents;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Fixed pdfplumber command. Input is always a server-resolved private original. */
@Component
public class PdfTableExtractor {
    private final String python;
    private final Path script;
    private final ObjectMapper json;
    public PdfTableExtractor(@Value("${research.python:python}") String python,
                             @Value("${research.table-worker:../research-worker/pdf_tables.py}") String script,ObjectMapper json) {
        this.python=python;this.script=Path.of(script).toAbsolutePath().normalize();this.json=json;
    }
    public Map<String,Object> extract(Path source,List<Map<String,Object>> regions) {
        if(!Files.isRegularFile(script))return Map.of("tables",List.of(),"errors",List.of(Map.of("status","FAILED","message","PDFPLUMBER_WORKER_NOT_INSTALLED")));
        Path directory=null;
        try {
            directory=Files.createTempDirectory("research-tables-");Path output=directory.resolve("tables.json"),log=directory.resolve("worker.log");
            var process=new ProcessBuilder(python,script.toString(),"--input",source.toAbsolutePath().toString(),"--output",output.toString(),"--regions",json.writeValueAsString(regions))
                    .redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                if(!process.waitFor(120,TimeUnit.SECONDS))throw new IllegalStateException("PDFPLUMBER_TIMEOUT");
                if(process.exitValue()!=0 || !Files.isRegularFile(output))throw new IllegalStateException("PDFPLUMBER_PROCESS_FAILED");
                if(Files.size(output)>25*1024*1024)throw new IllegalStateException("PDFPLUMBER_RESULT_TOO_LARGE");
                return json.readValue(output.toFile(),new TypeReference<LinkedHashMap<String,Object>>() { });
            } finally {if(process.isAlive())process.destroyForcibly();}
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt();throw new java.util.concurrent.CancellationException();
        } catch(Exception failure) {
            return Map.of("tables",List.of(),"errors",List.of(Map.of("status","FAILED","message",Objects.toString(failure.getMessage(),failure.getClass().getSimpleName()))));
        } finally {
            if(directory!=null)for(String name:List.of("tables.json","worker.log",""))try{Files.deleteIfExists(name.isEmpty()?directory:directory.resolve(name));}catch(Exception ignored){ }
        }
    }

    public static List<Map<String,Object>> ocrTables(String source,int page) {
        var tables=new ArrayList<Map<String,Object>>();var rows=new ArrayList<List<String>>();
        for(String line:(source+"\n").split("\\R",-1)) {
            if(line.strip().startsWith("|") && line.strip().endsWith("|")) {
                String value=line.strip();var cells=Arrays.stream(value.substring(1,value.length()-1).split("\\|",-1)).map(String::strip).toList();
                if(!cells.stream().allMatch(c->c.matches(":?-{2,}:?")))rows.add(cells);
            } else if(!rows.isEmpty()) {
                if(rows.size()>=2)tables.add(Map.of("page",page,"rows",List.copyOf(rows),"method","DEEPSEEK_OCR_MARKDOWN","status","OCR_UNVERIFIED","issues",List.of("单元格来自OCR原文，需核对数字、合并单元格和原页位置")));
                rows.clear();
            }
        }
        var html=Pattern.compile("(?is)<table[^>]*>(.*?)</table>").matcher(source);
        while(html.find()) {
            var htmlRows=new ArrayList<List<String>>();var tr=Pattern.compile("(?is)<tr[^>]*>(.*?)</tr>").matcher(html.group(1));
            while(tr.find()) {
                var cells=new ArrayList<String>();var td=Pattern.compile("(?is)<t[dh][^>]*>(.*?)</t[dh]>").matcher(tr.group(1));
                while(td.find())cells.add(td.group(1).replaceAll("<[^>]+>"," ").replace("&amp;","&").replace("&lt;","<").replace("&gt;",">").strip());
                if(!cells.isEmpty())htmlRows.add(cells);
            }
            if(!htmlRows.isEmpty())tables.add(Map.of("page",page,"rows",htmlRows,"method","DEEPSEEK_OCR_HTML","status","OCR_UNVERIFIED","issues",List.of("合并单元格与OCR数字仍需原页核验")));
        }
        return tables;
    }
}
