package com.alergoassist.consultation.infrastructure.adapter.in.grpc;

import com.alergoassist.consultation.application.Actor;
import io.grpc.*;
import java.util.Set; import java.util.UUID;
import org.springframework.security.oauth2.jwt.*;

public final class GrpcSecurity {
    static final Context.Key<Actor> ACTOR = Context.key("consultation.actor");
    static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> CORRELATION = Metadata.Key.of("x-correlation-id", Metadata.ASCII_STRING_MARSHALLER);
    private GrpcSecurity() {}
    public static ServerInterceptor interceptor(JwtDecoder decoder, boolean requireDeadline) { return new ServerInterceptor() {
        @Override public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
            try { if (requireDeadline && Context.current().getDeadline() == null) { call.close(Status.FAILED_PRECONDITION.withDescription("A gRPC deadline is required."),new Metadata()); return new ServerCall.Listener<>(){}; } String raw=headers.get(AUTHORIZATION); if(raw==null||!raw.startsWith("Bearer ")) throw new IllegalArgumentException(); Jwt jwt=decoder.decode(raw.substring(7)); UUID correlation=UUID.fromString(headers.get(CORRELATION)==null?UUID.randomUUID().toString():headers.get(CORRELATION)); Actor actor=new Actor(UUID.fromString(jwt.getSubject()),Set.copyOf(jwt.getClaimAsStringList("roles")),raw.substring(7),correlation); return Contexts.interceptCall(Context.current().withValue(ACTOR,actor),call,headers,next); }
            catch(Exception e) { call.close(Status.UNAUTHENTICATED.withDescription("Authentication failed."),new Metadata()); return new ServerCall.Listener<>(){}; }
        }
    }; }
}
