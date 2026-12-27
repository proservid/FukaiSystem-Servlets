package fukaisystem.application.attendance;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import javax.servlet.ServletResponse;

import fukaisystem.domain.attendance.DailyRecords;
import fukaisystem.domain.attendance.TimeRecord;
import fukaisystem.foundation.ServiceFoundation;

/**
 * 日次打刻データを登録し、表示用データを返す（CSV 取り込み）
 *
 * <p>
 * その日の T_打刻 を全件入れ替える。あわせて、その日の T_日次集計 も削除する。
 * 日次集計はこのあとクライアントが集計し直して {@link WriteWorkDaily} で登録するが、
 * MERGE は送った人の分しか上書きしないため、消しておかないと新しい CSV に含まれなくなった人の
 * 集計が古いまま残り、集計画面に表示され続ける。
 * 集計に不備がありクライアントが登録しなかった場合、その日の日次集計は空になる
 * （「修正を反映」で直すと登録される）。
 */
public class WriteRecords extends ServiceFoundation {

	@Override
	public Object transaction(Connection c, ServletResponse response, Object o) throws IOException, SQLException {
		DailyRecords dailyRecords = cast(response, o, DailyRecords.class);
		LocalDate date = dailyRecords.getWorkDate();
		List<TimeRecord> records = dailyRecords.getRecords();

		if (date == null || records == null) {
			return null;
		}
		// 全件入れ替えのため、消してから入れ終えるまで同じ年月日への登録を割り込ませない
		// ロックは T_打刻 → T_日次集計 の順に取る（DeleteRecord・RegisterModify と同じ向き）
		lock(c, "T_打刻", "年月日=?", date);
		lock(c, "T_日次集計", "年月日=?", date);
		try (
			PreparedStatement ps = c.prepareStatement(
				"DELETE FROM T_打刻 WHERE 年月日=?"
			);
		) {
			ps.setObject(1, date);
			ps.executeUpdate();
		}
		// CSV に含まれなくなった人の集計を残さないよう、その日の日次集計をいったん消す
		try (
			PreparedStatement ps = c.prepareStatement(
				"DELETE FROM T_日次集計 WHERE 年月日=?"
			);
		) {
			ps.setObject(1, date);
			ps.executeUpdate();
		}
		LocalDateTime now = LocalDateTime.now();
		try (
			PreparedStatement ps = c.prepareStatement(
				"INSERT INTO T_打刻 VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
			);
		) {
			for (TimeRecord record : records) {
				int i = 1;
				ps.setObject(i++, date);
				ps.setInt(i++, record.getEmployeeNo());
				ps.setInt(i++, record.getTimeCardNo());
				ps.setObject(i++, record.getClockIn());
				ps.setObject(i++, record.getGoOut());
				ps.setObject(i++, record.getReturnIn());
				ps.setObject(i++, record.getClockOut());
				ps.setString(i++, record.getNote());
				ps.setObject(i++, now);
				ps.setNull(i++, Types.TIMESTAMP);
				ps.addBatch();
			}
			ps.executeBatch();
		}
		boolean isHoliday = false;
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT 1 FROM T_祝日 WHERE 祝日=?"
			);
		) {
			ps.setObject(1, date);
			ResultSet rs = ps.executeQuery();
			if (rs.next()) {
				isHoliday = true;
			}
		}

		return DailyRecords.builder()
			.workDate(date)
			.records(records)
			.holiday(isHoliday)
			.registerDate(now)
			.build();
	}
}
