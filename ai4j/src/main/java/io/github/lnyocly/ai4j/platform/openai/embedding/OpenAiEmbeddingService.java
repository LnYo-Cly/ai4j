package io.github.lnyocly.ai4j.platform.openai.embedding;

import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.config.OpenAiConfig;
import io.github.lnyocly.ai4j.constant.Constants;
import io.github.lnyocly.ai4j.exception.AiHttpException;
import io.github.lnyocly.ai4j.exception.HttpErrorDecoder;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.network.UrlUtils;
import okhttp3.*;

import java.io.IOException;

/**
 * @Author cly
 * @Description TODO
 * @Date 2024/8/7 17:40
 */
public class OpenAiEmbeddingService implements IEmbeddingService {

    private final OpenAiConfig openAiConfig;
    private final OkHttpClient okHttpClient;

    public OpenAiEmbeddingService(Configuration configuration) {
        this.openAiConfig = configuration.getOpenAiConfig();
        this.okHttpClient = configuration.getOkHttpClient();
    }

    public OpenAiEmbeddingService(Configuration configuration, OpenAiConfig openAiConfig) {
        this.openAiConfig = openAiConfig;
        this.okHttpClient = configuration.getOkHttpClient();
    }


    @Override
    public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq)  throws Exception  {
        if(baseUrl == null || "".equals(baseUrl)) baseUrl = openAiConfig.getApiHost();
        if(apiKey == null || "".equals(apiKey)) apiKey = openAiConfig.getApiKey();
        String jsonString = JsonCodec.toJson(embeddingReq);

        Request.Builder requestBuilder = new Request.Builder()
                .url(UrlUtils.concatUrl(baseUrl, openAiConfig.getEmbeddingUrl()))
                .post(RequestBody.create(jsonString, MediaType.get(Constants.APPLICATION_JSON)));
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            requestBuilder.header("Authorization", "Bearer " + apiKey);
        }
        Request request = requestBuilder.build();
        try (Response execute = okHttpClient.newCall(request).execute()) {
            if (!execute.isSuccessful()) {
                AiHttpException decoded = HttpErrorDecoder.decode(execute);
                String codeStr = String.valueOf(decoded.getStatusCode());
                String msg = decoded.getMessage();
                if (msg == null || !msg.contains(codeStr)) {
                    throw HttpErrorDecoder.decode(decoded.getStatusCode(),
                            "OpenAI embedding request failed (HTTP " + codeStr + "): " + msg);
                }
                throw decoded;
            }
            ResponseBody body = execute.body();
            String bodyText = body == null ? "" : body.string();
            if (bodyText.trim().isEmpty()) {
                throw new IOException("OpenAI embedding response body is empty (HTTP " + execute.code() + ")");
            }
            return JsonCodec.fromJson(bodyText, EmbeddingResponse.class);
        }
    }

    @Override
    public EmbeddingResponse embedding(Embedding embeddingReq) throws Exception {
        return embedding(null, null, embeddingReq);
    }
}

