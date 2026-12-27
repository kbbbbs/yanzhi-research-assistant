package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;

/** Reads only visible completion deltas. The complete JSON still goes through the normal validator. */
final class AnswerStream {
    private static final int LIMIT=2*1024*1024;
    private AnswerStream() {}

    static String read(InputStream input,ObjectMapper json,BiConsumer<String,String> sink) throws IOException {
        var bytes=new FilterInputStream(input) {
            int left=LIMIT;
            @Override public int read(byte[] b,int off,int len) throws IOException {
                int n=super.read(b,off,Math.min(left+1,len));
                if(n>0 && (left-=n)<0)throw new IOException("生成流超过限制");
                return n;
            }
        };
        var lines=new BufferedReader(new InputStreamReader(bytes,StandardCharsets.UTF_8));
        var message=new StringBuilder();
        var result=new StringBuilder();
        var preview=new Preview();
        boolean complete=false;
        for(String line;(line=lines.readLine())!=null;){
            if(line.startsWith("data:")){
                if(!message.isEmpty())message.append('\n');
                message.append(line.substring(5).stripLeading());
                continue;
            }
            if(!line.isEmpty() || message.isEmpty())continue;
            String payload=message.toString().strip();
            message.setLength(0);
            if("[DONE]".equals(payload)){complete=true;break;}
            var root=json.readTree(payload);
            if(root==null || root.hasNonNull("error"))throw new IOException("模型增量返回错误");
            var choice=root.path("choices").path(0);
            if(choice.path("index").asInt(0)!=0)continue;
            var reason=choice.path("finish_reason");
            if(reason.isTextual()){
                if(!"stop".equals(reason.asText()))throw new IOException("模型未完整生成");
                complete=true;
            }
            var content=choice.path("delta").path("content");
            if(!content.isTextual() || content.asText().isEmpty())continue;
            String value=content.asText();
            result.append(value);
            String part=preview.accept(value);
            if(!part.isEmpty())sink.accept("DELTA",part);
        }
        if(!complete || result.toString().isBlank())throw new IOException("模型增量提前中断");
        return result.toString();
    }

    /** A streaming JSON string reader for claims[].text. Never publish prompt data, quote fields or reasoning. */
    static final class Preview {
        private boolean string,escape,selected,shown,prefix;
        private int depth,claims=-1,unicode,hex;
        private String key="";
        private final StringBuilder token=new StringBuilder();
        private char high;
        String accept(String input) throws IOException {
            var out=new StringBuilder();
            for(int i=0;i<input.length();i++){
                char c=input.charAt(i);
                if(!string){
                    if(Character.isWhitespace(c))continue;
                    if(c=='"'){
                        string=true;
                        selected="text".equals(key) && claims==2 && depth==3;
                        prefix=selected && shown;
                        token.setLength(0);
                        key="";
                    } else if(c==':')key=token.toString();
                    else if(c=='{' || c=='['){
                        depth++;
                        if(c=='[' && depth==2 && "claims".equals(key))claims=depth;
                        key="";
                    } else if(c=='}'||c==']'){
                        if(depth==claims)claims=-1;
                        depth--;key="";
                    } else key="";
                    continue;
                }
                if(unicode>0){
                    int digit=Character.digit(c,16);
                    if(digit<0)throw new IOException("无效 Unicode 转义");
                    hex=hex*16+digit;
                    if(--unicode>0)continue;
                    c=(char)hex;
                } else if(escape){
                    escape=false;
                    if(c=='u'){unicode=4;hex=0;continue;}
                    c=switch(c){case 'n'->'\n';case 'r'->'\r';case 't'->'\t';case 'b'->'\b';case 'f'->'\f';
                        case '"','/','\\'->c;default->throw new IOException("无效 JSON 转义");};
                } else if(c=='\\'){escape=true;continue;}
                else if(c=='"'){string=false;selected=false;high=0;continue;}
                if(token.length()<16)token.append(c);
                if(selected){
                    if(Character.isHighSurrogate(c)){high=c;continue;}
                    if(prefix){out.append('\n');prefix=false;}
                    if(high!=0){out.append(high);high=0;}
                    out.append(c);shown=true;
                }
            }
            return out.toString();
        }
    }
}
