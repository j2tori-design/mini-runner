package io.github.j2tori.minirunner.graphql

import graphql.ErrorClassification
import graphql.GraphQLError
import graphql.schema.DataFetchingEnvironment
import io.github.j2tori.minirunner.run.IdempotencyConflictException
import io.github.j2tori.minirunner.run.NotFoundException
import io.github.j2tori.minirunner.run.ServerBusyException
import jakarta.validation.ConstraintViolationException
import org.slf4j.LoggerFactory
import org.springframework.graphql.execution.DataFetcherExceptionResolverAdapter
import org.springframework.graphql.execution.ErrorType
import org.springframework.stereotype.Component

/**
 * 예외 → GraphQL 오류 분류. 클라이언트는 extensions.classification으로 분기한다.
 * - BAD_REQUEST: 입력을 고쳐야 함
 * - SERVER_BUSY: 잠시 뒤 같은 clientRequestId로 재시도하면 됨
 * - INTERNAL_ERROR: 내부 메시지는 숨긴다
 */
@Component
class GraphQlErrorResolver : DataFetcherExceptionResolverAdapter() {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun resolveToSingleError(ex: Throwable, env: DataFetchingEnvironment): GraphQLError? {
        val (type, message) = when (ex) {
            is NotFoundException -> ErrorType.NOT_FOUND to ex.message
            is ConstraintViolationException ->
                ErrorType.BAD_REQUEST to ex.constraintViolations.joinToString("; ") { "${it.propertyPath}: ${it.message}" }
            is IdempotencyConflictException -> ErrorType.BAD_REQUEST to ex.message
            is IllegalArgumentException -> ErrorType.BAD_REQUEST to ex.message
            is ServerBusyException -> SERVER_BUSY to ex.message
            else -> {
                log.error("처리되지 않은 오류: {}", env.executionStepInfo.path, ex)
                ErrorType.INTERNAL_ERROR to "서버 오류가 발생했습니다"
            }
        }
        return GraphQLError.newError()
            .errorType(type)
            .message(message ?: type.toString())
            .path(env.executionStepInfo.path)
            .location(env.field.sourceLocation)
            .build()
    }

    companion object {
        val SERVER_BUSY: ErrorClassification = ErrorClassification.errorClassification("SERVER_BUSY")
    }
}
