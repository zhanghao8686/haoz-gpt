package com.haozgpt.module.knowledge.document;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import com.knuddels.jtokkit.api.IntArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class Cl100kTokenCounter {

    private final Encoding encoding =
            Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);

    /**
     * 计算文本在 cl100k_base 下的 Token 数。
     *
     * @param text 待计算文本
     * @return Token 数
     */
    public int count(String text) {
        return encoding.countTokens(text == null ? "" : text);
    }

    /**
     * 将文本编码为便于测试和切片的 Token 列表。
     *
     * @param text 待编码文本
     * @return Token 列表
     */
    public List<Integer> encode(String text) {
        return encoding.encode(text == null ? "" : text).boxed();
    }

    /**
     * 将一段 Token 解码为文本。
     *
     * @param tokens Token 列表
     * @return 解码文本
     */
    public String decode(List<Integer> tokens) {
        IntArrayList values = new IntArrayList(tokens.size());
        tokens.forEach(values::add);
        return encoding.decode(values);
    }
}
