package com.tomato;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class TomatoApplicationTests {

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private StringRedisTemplate redisTemplate;

	@Test
	void contextLoadsAndSchemaMigrated() {
		List<String> tables = jdbcTemplate.queryForList(
				"""
				SELECT table_name
				FROM information_schema.tables
				WHERE table_schema = 'public'
				""",
				String.class
		);

		assertThat(tables).contains(
				"users",
				"restaurants",
				"riders",
				"orders",
				"order_items",
				"offers",
				"order_events",
				"payment_events"
		);
	}

	@Test
	void redisIsReachable() {
		String pong = redisTemplate.getConnectionFactory().getConnection().ping();
		assertThat(pong).isEqualTo("PONG");
	}

	@Test
	void riderCapacityConstraintEnforcedByDatabase() {
		Long userId = jdbcTemplate.queryForObject(
				"INSERT INTO users (role, name) VALUES ('RIDER', 'Test Rider') RETURNING id",
				Long.class
		);
		jdbcTemplate.update("INSERT INTO riders (user_id, capacity, active_orders) VALUES (?, 2, 2)", userId);

		assertThatThrownBy(() ->
				jdbcTemplate.update("UPDATE riders SET active_orders = 3 WHERE user_id = ?", userId)
		).isInstanceOf(DataIntegrityViolationException.class);
	}

}
