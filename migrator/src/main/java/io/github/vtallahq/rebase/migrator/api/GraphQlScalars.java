package io.github.vtallahq.rebase.migrator.api;

import graphql.GraphQLContext;
import graphql.execution.CoercedVariables;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.GraphQLScalarType;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.function.Function;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.graphql.execution.RuntimeWiringConfigurer;

/** The schema's own scalars. None is ever an argument, so they only need to be written out. */
@Configuration
class GraphQlScalars {
  @Bean
  RuntimeWiringConfigurer scalars() {
    return wiring ->
        wiring
            .scalar(outputOnly("Instant", Object::toString))
            .scalar(
                outputOnly(
                    "LocalDateTime",
                    v -> DateTimeFormatter.ISO_LOCAL_DATE_TIME.format((LocalDateTime) v)))
            .scalar(outputOnly("JSON", v -> v));
  }

  private static GraphQLScalarType outputOnly(String name, Function<Object, Object> write) {
    return GraphQLScalarType.newScalar()
        .name(name)
        .coercing(
            new Coercing<Object, Object>() {
              @Override
              public Object serialize(Object value, GraphQLContext context, Locale locale) {
                return write.apply(value);
              }

              @Override
              public Object parseValue(Object input, GraphQLContext context, Locale locale) {
                throw new CoercingParseValueException(name + " cannot be an argument");
              }

              @Override
              public Object parseLiteral(
                  Value<?> input,
                  CoercedVariables variables,
                  GraphQLContext context,
                  Locale locale) {
                throw new CoercingParseLiteralException(name + " cannot be an argument");
              }
            })
        .build();
  }
}
