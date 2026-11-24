package com.acme.cmdb.security;

import com.acme.cmdb.common.audit.AuditEntry;
import com.acme.cmdb.common.audit.Audited;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;

/**
 * Writes one audit entry after every successful {@link Audited} invocation.
 *
 * <p>A failing audit sink must never turn a successful business operation into
 * an error, so exceptions from the writer are logged and swallowed. The
 * transaction of the audited method has already committed by the time the
 * advice runs (the advice is not transactional itself).</p>
 */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class AuditAspect {

    private static final System.Logger LOG = System.getLogger(AuditAspect.class.getName());

    private final AuditWriter auditWriter;

    public AuditAspect(AuditWriter auditWriter) {
        this.auditWriter = auditWriter;
    }

    @Around("@annotation(audited)")
    public Object around(ProceedingJoinPoint joinPoint, Audited audited) throws Throwable {
        Object result = joinPoint.proceed();
        try {
            auditWriter.record(new AuditEntry(
                    UserContext.actor(),
                    audited.action(),
                    objectType(joinPoint, audited),
                    objectId(joinPoint, audited, result),
                    null,
                    null,
                    UserContext.requestId()));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "Audit write failed for " + audited.action(), e);
        }
        return result;
    }

    private static String objectType(ProceedingJoinPoint joinPoint, Audited audited) {
        if (!audited.objectType().isBlank()) {
            return audited.objectType();
        }
        String name = joinPoint.getTarget().getClass().getSimpleName();
        return name.endsWith("Service") ? name.substring(0, name.length() - "Service".length())
                : name;
    }

    private static String objectId(ProceedingJoinPoint joinPoint, Audited audited, Object result) {
        String fromResult = idOf(result);
        if (fromResult != null) {
            return fromResult;
        }
        Object[] args = joinPoint.getArgs();
        int index = audited.idParam();
        if (index >= 0 && index < args.length && args[index] != null) {
            return args[index].toString();
        }
        Method method = ((MethodSignature) joinPoint.getSignature()).getMethod();
        LOG.log(System.Logger.Level.DEBUG, "Audit " + audited.action() + " on "
                + method.getName() + " has no object id");
        return null;
    }

    private static String idOf(Object result) {
        if (result == null) {
            return null;
        }
        if (result instanceof Number number) {
            return number.toString();
        }
        try {
            Method id = result.getClass().getMethod("id");
            Object value = id.invoke(result);
            return value == null ? null : value.toString();
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }
}