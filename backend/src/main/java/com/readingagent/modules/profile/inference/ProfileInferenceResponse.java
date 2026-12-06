package com.readingagent.modules.profile.inference;

import java.util.List;

public record ProfileInferenceResponse(List<InferredFacetDraft> facets) {
}
