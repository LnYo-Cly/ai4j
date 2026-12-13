package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.extension.ExtensionRegistry;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidateStore;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistiller;
import io.github.lnyocly.ai4j.rag.eval.AnnotationStore;
import io.github.lnyocly.ai4j.rag.eval.FeedbackStore;
import io.github.lnyocly.ai4j.rag.eval.OnlineCaseHarvester;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAssetStore;
import io.github.lnyocly.ai4j.rag.pipeline.RagPipeline;
import io.github.lnyocly.ai4j.rag.version.DocumentVersionStore;
import io.github.lnyocly.ai4j.rag.version.InMemoryDocumentVersionStore;
import io.github.lnyocly.ai4j.web.rag.RagAguiAdapter;
import io.github.lnyocly.ai4j.web.spring.AiWebStreamOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Strictly opt-in auto-configuration exposing {@link RagRestController} and
 * {@link RagVersionedKnowledgeController} when {@code ai.rag.web.enabled=true}
 * and Spring WebMVC, {@code ai4j-rag}, and {@code ai4j-web} are present on the classpath.
 */
@Configuration(proxyBeanMethods = false)
@AutoConfigureAfter({RagAutoConfiguration.class, AiWebAutoConfiguration.class, AiHarnessAutoConfiguration.class})
@ConditionalOnClass({RestController.class, RagPipeline.class, RagAguiAdapter.class})
@ConditionalOnBean(RagPipeline.class)
@ConditionalOnProperty(prefix = "ai.rag.web", name = "enabled", havingValue = "true", matchIfMissing = false)
public class RagWebAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public DocumentVersionStore ragDocumentVersionStore() {
        return new InMemoryDocumentVersionStore();
    }

    @Bean
    @ConditionalOnMissingBean
    public RagRestController ragRestController(
            RagPipeline ragPipeline,
            ObjectProvider<RagProperties> ragPropertiesProvider,
            ObjectProvider<MediaAssetStore> mediaAssetStoreProvider,
            ObjectProvider<RagAguiAdapter> ragAguiAdapterProvider,
            ObjectProvider<AiWebStreamOptions> streamOptionsProvider,
            ObjectProvider<OnlineCaseHarvester> onlineCaseHarvesterProvider,
            ObjectProvider<KnowledgeDistiller> knowledgeDistillerProvider,
            ObjectProvider<FeedbackStore> feedbackStoreProvider,
            ObjectProvider<AnnotationStore> annotationStoreProvider,
            ObjectProvider<KnowledgeCandidateStore> knowledgeCandidateStoreProvider,
            ObjectProvider<RagWebRequestAuthorizer> webRequestAuthorizerProvider,
            ObjectProvider<RagFilterExpressionResolver> filterExpressionResolverProvider,
            ObjectProvider<RagHarnessRbacBridge> rbacBridgeProvider) {
        RagWebRequestAuthorizer effectiveAuthorizer = RagRestSecuritySupport.composeAuthorizer(
                webRequestAuthorizerProvider.getIfAvailable(),
                rbacBridgeProvider == null ? null : rbacBridgeProvider.getIfAvailable());
        return new RagRestController(
                ragPipeline,
                ragPropertiesProvider.getIfAvailable(),
                mediaAssetStoreProvider.getIfAvailable(),
                ragAguiAdapterProvider.getIfAvailable(),
                streamOptionsProvider.getIfAvailable(),
                onlineCaseHarvesterProvider.getIfAvailable(),
                knowledgeDistillerProvider.getIfAvailable(),
                feedbackStoreProvider.getIfAvailable(),
                annotationStoreProvider.getIfAvailable(),
                knowledgeCandidateStoreProvider.getIfAvailable(),
                effectiveAuthorizer,
                filterExpressionResolverProvider.getIfAvailable(),
                null);
    }

    @Bean
    @ConditionalOnMissingBean
    public RagVersionedKnowledgeController ragVersionedKnowledgeController(
            DocumentVersionStore documentVersionStore,
            RagPipeline ragPipeline,
            ObjectProvider<KnowledgeDistiller> knowledgeDistillerProvider,
            ObjectProvider<RagWebRequestAuthorizer> webRequestAuthorizerProvider,
            ObjectProvider<RagHarnessRbacBridge> rbacBridgeProvider) {
        return new RagVersionedKnowledgeController(
                documentVersionStore,
                ragPipeline,
                knowledgeDistillerProvider.getIfAvailable(),
                webRequestAuthorizerProvider.getIfAvailable(),
                rbacBridgeProvider == null ? null : rbacBridgeProvider.getIfAvailable());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(HarnessAuthorizer.class)
    static class RagHarnessRbacConfiguration {

        @Bean
        @ConditionalOnBean(HarnessAuthorizer.class)
        @ConditionalOnMissingBean
        public RagHarnessRbacBridge ragHarnessRbacBridge(
                HarnessAuthorizer harnessAuthorizer,
                ObjectProvider<List<IdentityProvider>> identityProvidersProvider,
                ObjectProvider<ExtensionRegistry> extensionRegistryProvider) {
            return new RagHarnessRbacBridge(
                    harnessAuthorizer,
                    identityProvidersProvider == null ? null : identityProvidersProvider.getIfAvailable(),
                    extensionRegistryProvider == null ? null : extensionRegistryProvider.getIfAvailable(),
                    null);
        }
    }
}
