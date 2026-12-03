package club.getagrip.dday.support

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.simple.JdbcClient
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import javax.sql.DataSource

object QueryLog {
    private val statements = mutableListOf<String>()

    fun reset() {
        synchronized(statements) { statements.clear() }
    }

    fun record(sql: String) {
        synchronized(statements) { statements += sql }
    }

    fun snapshot(): List<String> =
        synchronized(statements) {
            statements.map { it.replace(Regex("\\s+"), " ").trim() }
        }
}

@TestConfiguration
class QueryCountConfig {
    @Bean
    fun jdbcClient(dataSource: DataSource): JdbcClient = JdbcClient.create(CountingDataSource(dataSource))
}

private class CountingDataSource(
    private val delegate: DataSource,
) : DataSource by delegate {
    override fun getConnection(): Connection = counted(delegate.connection)

    override fun getConnection(
        username: String,
        password: String,
    ): Connection = counted(delegate.getConnection(username, password))

    private fun counted(connection: Connection): Connection =
        Proxy.newProxyInstance(
            connection.javaClass.classLoader,
            arrayOf(Connection::class.java),
            CountingConnection(connection),
        ) as Connection
}

private class CountingConnection(
    private val connection: Connection,
) : InvocationHandler {
    override fun invoke(
        proxy: Any,
        method: Method,
        args: Array<out Any>?,
    ): Any? {
        if (method.name == "prepareStatement" || method.name == "prepareCall") {
            val sql = args?.firstOrNull() as? String
            if (sql != null) {
                QueryLog.record(sql)
            }
        }
        return try {
            method.invoke(connection, *(args ?: emptyArray()))
        } catch (ex: InvocationTargetException) {
            throw ex.cause ?: ex
        }
    }
}
