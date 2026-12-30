package com.hwans.screenshareserver.common.config;

import com.hwans.screenshareserver.service.authentication.UserAuthenticationDetails;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import springfox.documentation.builders.ApiInfoBuilder;
import springfox.documentation.builders.PathSelectors;
import springfox.documentation.builders.RequestHandlerSelectors;
import springfox.documentation.service.*;
import springfox.documentation.spi.DocumentationType;
import springfox.documentation.spi.service.contexts.SecurityContext;
import springfox.documentation.spring.web.plugins.Docket;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@Configuration
public class SwaggerConfig {
    private static final String SWAGGER2_CONTROLLER = "swagger2ControllerWebMvc";

    /**
     * Leaves only the OpenAPI 3 document (/v3/api-docs), the one Swagger UI reads.
     * springfox cannot write the bearer scheme below in the Swagger 2 format, so /v2/api-docs always
     * ended in an internal server error, and it has no setting to turn that address off.
     */
    @Bean
    static BeanFactoryPostProcessor withoutSwagger2Document() {
        return beanFactory -> {
            BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory;
            if (registry.containsBeanDefinition(SWAGGER2_CONTROLLER)) {
                registry.removeBeanDefinition(SWAGGER2_CONTROLLER);
            }
        };
    }

    @Bean
    public Docket api() {
        return new Docket(DocumentationType.OAS_30)
                .apiInfo(apiInfo())
                .securityContexts(Arrays.asList(securityContext()))
                .ignoredParameterTypes(UserAuthenticationDetails.class)
                .securitySchemes(authenticationSchemes())
                .select()
                .apis(RequestHandlerSelectors.basePackage("com.hwans.screenshareserver.controller"))
                .paths(PathSelectors.any())
                .build();
    }

    private ApiInfo apiInfo() {
        return new ApiInfoBuilder()
                .title("ScreenShare-Server")
                .description("API Description")
                .version("v1")
                .build();
    }

    private List<SecurityScheme> authenticationSchemes() {
        HttpAuthenticationScheme authenticationScheme = HttpAuthenticationScheme
                .JWT_BEARER_BUILDER
                .name("JWT")
                .build();
        return Collections.singletonList(authenticationScheme);
    }

    private SecurityContext securityContext() {
        return SecurityContext.builder()
                .securityReferences(defaultAuth())
                .build();
    }

    private List<SecurityReference> defaultAuth() {
        AuthorizationScope authorizationScope = new AuthorizationScope("global", "accessEverything");
        AuthorizationScope[] authorizationScopes = new AuthorizationScope[1];
        authorizationScopes[0] = authorizationScope;
        return Arrays.asList(new SecurityReference("JWT", authorizationScopes));
    }
}
