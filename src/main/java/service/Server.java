package service;

import java.util.Arrays;
import java.util.List;
import org.apache.catalina.core.StandardHost;
import org.apache.catalina.valves.ErrorReportValve;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;

/** What application.yaml cannot say. */
@Configuration(proxyBeanMethods = false)
class Server {

    /** A client has this long to go on with a body. */
    private static final int BODY_TIMEOUT_MILLIS = 15_000;

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> bodyTimeout() {
        return factory -> factory.addConnectorCustomizers(connector -> {
            if (connector.getProtocolHandler() instanceof AbstractHttp11Protocol<?> protocol) {
                protocol.setDisableUploadTimeout(false);
                protocol.setConnectionUploadTimeout(BODY_TIMEOUT_MILLIS);
            }
        });
    }

    /** Tomcat's page for a request that never gets to {@link Problems}, such as a malformed one, gives it away. */
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> noErrorPage() {
        return factory -> factory.addContextCustomizers(context -> {
            var host = (StandardHost) context.getParent();
            host.setErrorReportValveClass("");
            Arrays.stream(host.getPipeline().getValves())
                    .filter(ErrorReportValve.class::isInstance)
                    .forEach(host.getPipeline()::removeValve);
        });
    }

    /** Refuse {"name": 1} instead of making a text of it. */
    @Bean
    JsonMapperBuilderCustomizer strictTexts() {
        return builder -> builder.withCoercionConfig(
                LogicalType.Textual,
                texts -> List.of(CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.Boolean)
                        .forEach(shape -> texts.setCoercion(shape, CoercionAction.Fail)));
    }
}
