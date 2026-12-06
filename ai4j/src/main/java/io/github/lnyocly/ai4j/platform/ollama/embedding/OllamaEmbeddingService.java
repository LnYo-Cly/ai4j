package io.github.lnyocly.ai4j.platform.ollama.embedding;

import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.config.OllamaConfig;
import io.github.lnyocly.ai4j.constant.Constants;
import io.github.lnyocly.ai4j.convert.embedding.EmbeddingParameterConvert;
import io.github.lnyocly.ai4j.convert.embedding.EmbeddingResultConvert;
import io.github.lnyocly.ai4j.exception.AiHttpException;
import io.github.lnyocly.ai4j.exception.HttpErrorDecoder;
import io.github.lnyocly.ai4j.platform.ollama.embedding.entity.OllamaEmbedding;
import io.github.lnyocly.ai4j.platform.ollama.embedding.entity.OllamaEmbeddingResponse;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.Embedding;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingObject;
import io.github.lnyocly.ai4j.platform.openai.embedding.entity.EmbeddingResponse;
import io.github.lnyocly.ai4j.platform.openai.usage.Usage;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.service.IEmbeddingService;
import io.github.lnyocly.ai4j.network.UrlUtils;
import okhttp3.*;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * @Author cly
 * @Description TODO
 * @Date 2025/2/28 15:52
 */
public class OllamaEmbeddingService implements IEmbeddingService, EmbeddingParameterConvert<OllamaEmbedding>, EmbeddingResultConvert<OllamaEmbeddingResponse> {
    private static final MediaType JSON_MEDIA_TYPE = MediaType.get(Constants.APPLICATION_JSON);

    private final OllamaConfig ollamaConfig;
    private final OkHttpClient okHttpClient;

    public OllamaEmbeddingService(Configuration configuration) {
        this.ollamaConfig = configuration.getOllamaConfig();
        this.okHttpClient = configuration.getOkHttpClient();
    }

    public OllamaEmbeddingService(Configuration configuration, OllamaConfig ollamaConfig) {
        this.ollamaConfig = ollamaConfig;
        this.okHttpClient = configuration.getOkHttpClient();
    }

    @Override
    public EmbeddingResponse embedding(String baseUrl, String apiKey, Embedding embeddingReq) throws Exception {
        if(baseUrl == null || "".equals(baseUrl)) baseUrl = ollamaConfig.getApiHost();
        if(apiKey == null || "".equals(apiKey)) apiKey = ollamaConfig.getApiKey();
        String jsonString = JsonCodec.toJson(convertEmbeddingRequest(embeddingReq));

        Request.Builder builder = new Request.Builder()
                .url(UrlUtils.concatUrl(baseUrl, ollamaConfig.getEmbeddingUrl()))
                .post(RequestBody.create(jsonString, JSON_MEDIA_TYPE));
        if(StringUtils.isNotBlank(apiKey)) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        Request request = builder.build();

        try (Response execute = okHttpClient.newCall(request).execute()) {
            if (!execute.isSuccessful()) {
                AiHttpException decoded = HttpErrorDecoder.decode(execute);
                String codeStr = String.valueOf(decoded.getStatusCode());
                String msg = decoded.getMessage();
                if (msg == null || !msg.contains(codeStr)) {
                    throw HttpErrorDecoder.decode(decoded.getStatusCode(),
                            "Ollama embedding request failed (HTTP " + codeStr + "): " + msg);
                }
                throw decoded;
            }
            ResponseBody body = execute.body();
            String bodyText = body == null ? "" : body.string();
            if (bodyText.trim().isEmpty()) {
                throw new IOException("Ollama embedding response body is empty (HTTP " + execute.code() + ")");
            }
            OllamaEmbeddingResponse ollamaEmbeddingResponse = JsonCodec.fromJson(bodyText, OllamaEmbeddingResponse.class);
            if (ollamaEmbeddingResponse == null) {
                throw new IOException("Ollama embedding response parsed to null (HTTP " + execute.code() + ")");
            }
            return convertEmbeddingResponse(ollamaEmbeddingResponse);
        }
    }

    @Override
    public EmbeddingResponse embedding(Embedding embeddingReq) throws Exception {
        return this.embedding(null, null, embeddingReq);
    }

    @Override
    public OllamaEmbedding convertEmbeddingRequest(Embedding embeddingRequest) {
        Object input = embeddingRequest.getInput();
        if (input instanceof List<?>) {
            return OllamaEmbedding.builder()
                    .model(embeddingRequest.getModel())
                    .input(castStringList(input))
                    .build();
        }
        return OllamaEmbedding.builder()
                .model(embeddingRequest.getModel())
                .input((String) input)
                .build();
    }

    @Override
    public EmbeddingResponse convertEmbeddingResponse(OllamaEmbeddingResponse ollamaEmbeddingResponse) {
        EmbeddingResponse.EmbeddingResponseBuilder builder = EmbeddingResponse.builder()
                .model(ollamaEmbeddingResponse.getModel())
                .object("list")
                .usage(new Usage(ollamaEmbeddingResponse.getPromptEvalCount(), 0, ollamaEmbeddingResponse.getPromptEvalCount()));
        List<EmbeddingObject> embeddingObjects = new ArrayList<>();
        List<List<Float>> embeddings = ollamaEmbeddingResponse.getEmbeddings();
        if (embeddings != null) {
            for (int i = 0; i < embeddings.size(); i++) {
                EmbeddingObject embeddingObject = new EmbeddingObject();
                embeddingObject.setIndex(i);
                embeddingObject.setEmbedding(embeddings.get(i));
                embeddingObject.setObject("embedding");
                embeddingObjects.add(embeddingObject);
            }
        }
        builder.data(embeddingObjects);
        return builder.build();
    }

    @SuppressWarnings("unchecked")
    private List<String> castStringList(Object input) {
        return (List<String>) input;
    }
}

