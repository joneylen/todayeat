package com.todayeat.recipe;

import com.todayeat.common.ApiException;
import com.todayeat.integration.ModelClient;
import com.todayeat.quota.ModelQuota;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

@Service
class CookingModel {
    record Outcome(List<String> recognized, Object recipe, String failure, String scope,
                   String blockedBy) {
        static Outcome failed(String failure) { return new Outcome(null, null, failure, null, null); }
        static Outcome blocked(String scope, int sequence) {
            return new Outcome(null, null, "QUOTA", scope, sequence == 1 ? "USER_CALL" : "INTERNAL_RETRY");
        }
    }

    private final ModelQuota quota;
    private final ObjectProvider<ModelClient> clients;
    private final RecipeValidator validator;
    private final CookingRepository db;
    private final Clock clock;

    CookingModel(ModelQuota quota, ObjectProvider<ModelClient> clients, RecipeValidator validator,
                 CookingRepository db, Clock clock) {
        this.quota = quota;
        this.clients = clients;
        this.validator = validator;
        this.db = db;
        this.clock = clock;
    }

    Outcome call(CookingRepository.Operation op, byte[] image, List<String> items) {
        ModelClient client = clients.getIfAvailable();
        if (client == null) return Outcome.failed("MODEL");
        String feedback = null;
        for (int sequence = 1; sequence <= 2; sequence++) {
            var permit = quota.reserve(op.user(), op.flow(), op.id(), sequence, client.model(), op.deadline());
            if (permit.inactive()) return Outcome.failed("TIMEOUT");
            if (permit.blockedScope() != null) return Outcome.blocked(permit.blockedScope(), sequence);
            permit = quota.claim(permit, sequence, false);
            ModelClient.Reply reply;
            long start = System.nanoTime();
            while (true) {
                if (permit.inactive()) return Outcome.failed("TIMEOUT");
                if (permit.blockedScope() != null) return Outcome.blocked(permit.blockedScope(), sequence);
                var authority = permit;
                var input = new ModelClient.Input(op.id(), permit.attempt(), sequence, op.kind(), op.version(), image, items,
                        op.deadline(), feedback, "todayeat-v1", MenuRules.isMenuPayload(op.payload()) ? op.payload() : null);
                try {
                    reply = Objects.requireNonNull(client.call(input, () -> quota.verifyHandoff(authority)));
                    break;
                } catch (ModelQuota.ExpiredPermit expired) {
                    if (expired.rollover) {
                        permit = quota.claim(permit, sequence, true);
                        continue;
                    }
                    reply = new ModelClient.Reply(new ModelClient.Evidence(ModelClient.Dispatch.NOT_SENT,
                            "NOT_SENT", permit.attempt().toString(), clock.instant()), null, "TIMEOUT", false, null);
                    break;
                } catch (RuntimeException failure) {
                    reply = new ModelClient.Reply(null, null, "NETWORK", false, null);
                    break;
                }
            }
            ModelClient.Evidence evidence = evidence(reply.evidence(), permit.attempt());
            String failure = switch (Objects.toString(reply.failure(), "")) {
                case "" -> null;
                case "NETWORK", "MODEL", "TIMEOUT" -> reply.failure();
                default -> "MODEL";
            };
            if (!clock.instant().isBefore(op.deadline())) failure = "TIMEOUT";
            if (failure == null && evidence.dispatch() != ModelClient.Dispatch.SENT) failure = "NETWORK";
            List<String> recognized = null;
            Object recipe = null;
            String validation = null;
            if (failure == null) {
                try {
                    if (op.recognitionCall()) {
                        if (reply.output() == null) throw new RecipeValidator.Invalid("SCHEMA");
                        recognized = RecipeValidator.items(reply.output().path("items"), true);
                    } else if (MenuRules.isMenuPayload(op.payload())) {
                        JsonNode context = op.payload();
                        if ("REPLACE".equals(context.path("mode").stringValue())) {
                            RecipeValidator.Recipe dish = validator.replacement(reply.output(), items,
                                    context.path("replaceDishId").asText("d1"));
                            var source = db.result(UUID.fromString(context.path("sourceResultId").asText()));
                            if (source == null) throw new RecipeValidator.Invalid("SCHEMA");
                            recipe = MenuMerger.merge(source.recipe(), dish, context);
                        } else {
                            recipe = MenuMerger.checkRefresh(validator.menu(reply.output(), items, context.path("diners").asInt(2),
                                    context.path("minDishes").asInt(3), context.path("maxDishes").asInt(4)),
                                    context.path("previousDishNames"));
                        }
                    } else {
                        recipe = validator.recipe(reply.output(), items);
                    }
                    validation = "PASS";
                } catch (RecipeValidator.Invalid invalid) {
                    failure = "VALIDATION";
                    validation = invalid.category;
                } catch (ApiException invalid) {
                    failure = "VALIDATION";
                    validation = "SCHEMA";
                } catch (RuntimeException storage) {
                    failure = "STORAGE";
                }
            }
            long elapsed = Math.ceilDiv(System.nanoTime() - start, 1_000_000);
            quota.settle(permit, evidence, failure, validation, reply.usage(), elapsed);
            if (failure == null) return new Outcome(recognized, recipe, null, null, null);
            boolean retryable = switch (failure) {
                case "VALIDATION" -> true;
                case "NETWORK" -> reply.temporary();
                case "MODEL" -> reply.temporary() && evidence.dispatch() == ModelClient.Dispatch.SENT;
                default -> false;
            };
            if (sequence == 2 || !retryable || evidence.dispatch() == ModelClient.Dispatch.UNKNOWN ||
                    !clock.instant().plusMillis(1000).isBefore(op.deadline())) return Outcome.failed(failure);
            feedback = validation;
        }
        throw new IllegalStateException("Model attempt limit");
    }

    private ModelClient.Evidence evidence(ModelClient.Evidence evidence, java.util.UUID attempt) {
        if (evidence != null && evidence.dispatch() != null && evidence.at() != null &&
                evidence.reference() != null && evidence.reference().matches("[a-zA-Z0-9_-]{1,64}")) {
            if (evidence.dispatch() == ModelClient.Dispatch.SENT &&
                    ("OUTBOUND_HANDOFF".equals(evidence.type()) || "PROVIDER_RECEIPT".equals(evidence.type()))) return evidence;
            if (evidence.dispatch() == ModelClient.Dispatch.NOT_SENT && "NOT_SENT".equals(evidence.type())) return evidence;
        }
        return new ModelClient.Evidence(ModelClient.Dispatch.UNKNOWN, null, attempt.toString(), Instant.now(clock));
    }
}
