package fukaisystem.application.attendance;

import java.io.IOException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;

import javax.servlet.ServletResponse;

import fukaisystem.dto.attendance.DeleteRecordDTO;
import fukaisystem.foundation.ServiceFoundation;

/**
 * 指定した年月日・人員の打刻を削除する（編集画面の「行の削除」）
 *
 * <p>
 * T_打刻 と T_打刻修正 には削除日時を立て（論理削除）、T_日次集計 の該当行は削除する。
 * 集計画面（{@link ReadAll}・{@link ReadPersonal}）は T_日次集計 を直接読むため、
 * 日次集計を残すと削除した人のその日の集計が表示され続ける。
 * T_日次集計 には削除日時の列がないため物理削除とする（打刻のない人は集計の対象外のため、
 * 再集計した場合と同じ結果になる）。
 *
 * <p>
 * 3 つの表をまとめて更新するため、更新の前に対象行を
 * {@link #lock(Connection, String, String, Object...)} でロックし、
 * 同じ年月日・人員の登録や削除が割り込まないようにする。ロックは T_打刻 → T_打刻修正 → T_日次集計 の順に取る
 * （{@link RegisterModify}・{@link WriteRecords} も同じ向きのため、デッドロックにならない）。
 */
public class DeleteRecord extends ServiceFoundation {

	/** ロック・更新の対象を特定する条件 */
	private static final String KEY_CONDITION = "年月日=? AND 人員CD=?";

	@Override
	public Object transaction(Connection c, ServletResponse response, Object o) throws IOException, SQLException {

		DeleteRecordDTO dto = cast(response, o, DeleteRecordDTO.class);
		if (dto == null) {
			return null;
		}
		Date date = new Date(dto.getDate().getTime());
		int memberCD = dto.getMemberCD();

		lock(c, "T_打刻", KEY_CONDITION, date, memberCD);
		lock(c, "T_打刻修正", KEY_CONDITION, date, memberCD);
		lock(c, "T_日次集計", KEY_CONDITION, date, memberCD);

		LocalDateTime now = LocalDateTime.now();
		int count = 0;
		try (
				PreparedStatement ps = c.prepareStatement("UPDATE T_打刻 SET 削除日時=? WHERE " + KEY_CONDITION);) {
			ps.setObject(1, now);
			ps.setDate(2, date);
			ps.setInt(3, memberCD);
			count += ps.executeUpdate();
		}
		try (
				PreparedStatement ps = c.prepareStatement("UPDATE T_打刻修正 SET 削除日時=? WHERE " + KEY_CONDITION);) {
			ps.setObject(1, now);
			ps.setDate(2, date);
			ps.setInt(3, memberCD);
			count += ps.executeUpdate();
		}
		// 集計画面に削除した人の集計が残らないよう、その日の日次集計も削除する
		try (
				PreparedStatement ps = c.prepareStatement("DELETE FROM T_日次集計 WHERE " + KEY_CONDITION);) {
			ps.setDate(1, date);
			ps.setInt(2, memberCD);
			count += ps.executeUpdate();
		}

		// null を返すと access() がロールバックしてしまうため、必ず件数を返す
		return Integer.valueOf(count);
	}
}
