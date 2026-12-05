package com.readingagent.modules.pipeline.embedding;

import java.util.List;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnBean(EmbeddingModel.class)
public class SpringAiEmbeddingClient implements EmbeddingClient {
    private final EmbeddingModel embeddingModel;
    private final String modelName;
    private final int dimensions;

    public SpringAiEmbeddingClient(
            EmbeddingModel embeddingModel,
            @Value("${pipeline.embedding.model}") String modelName,
            @Value("${pipeline.embedding.expected-dimensions}") int dimensions) {
        this.embeddingModel = embeddingModel;
        this.modelName = modelName;
        this.dimensions = dimensions;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        return embeddingModel.embed(texts);
    }

    @Override
    public String modelName() {
        return modelName;
    }

    @Override
    public int dimensions() {
        return dimensions;
    }
}
