package fukaisystem.application.aggregate;

import java.io.IOException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Calendar;

import javax.servlet.ServletResponse;

import fukaisystem.foundation.ServiceFoundation;

/**
 * 指定した年月の〆を解除する
 *
 * その期間の指定納品書の〆FLG を下ろす。納品書の無い月を〆たときに入れた印の指定納品書
 * (ID が負。{@link SetClose})は消す。
 *
 * @author kameura
 *
 */
public class SetRelease extends ServiceFoundation {

	/**
	 * 〆の解除と印の削除を 1 つのトランザクションで行うため、transaction を上書きする
	 */
	@Override
	public Object transaction(Connection c, ServletResponse response, Object o) throws IOException, SQLException {

		Date from = cast(response, o, Date.class);
		Calendar target = Calendar.getInstance();
		target.setTime(from); // 今月1日
		int month = target.get(Calendar.MONTH) + 1;
		target.add(Calendar.MONTH, 1); // 翌月1日
		Date to = new Date(target.getTimeInMillis());
		target.setTime(from); // 今月1日（次の2014年判定のためにこのタイミングでセットする必要がある）

		Date from2 = null;
		Date to2 = null;

		if (target.get(Calendar.YEAR) < 2014) { // 2013年以前は25日〆
			if (target.get(Calendar.MONTH) == 11) { // 12月は11月26日から12月31日
				to2 = to;
				target.add(Calendar.DATE, 25); // 今月26日
				target.add(Calendar.MONTH, -1); // 先月26日
				from2 = new Date(target.getTimeInMillis());
			} else {
				target.add(Calendar.DATE, 25); // 今月26日
				to2 = new Date(target.getTimeInMillis());
				if (target.get(Calendar.MONTH) == 0) { // 1月は1月1日から1月25日
					from2 = from;
				} else {
					target.add(Calendar.MONTH, -1); // 先月26日
					from2 = new Date(target.getTimeInMillis());
				}
			}
		} else { // 2014年以後は月末〆
			to2 = to;
			from2 = from;
		}

		String sql = "UPDATE T_指定納品書"
			+ " SET 〆FLG = 'false'"
			+ " WHERE 納品書日>=? and 納品書日<?";
		try (
			PreparedStatement ps = c.prepareStatement(sql);
		) {
			int n = 1;
			ps.setDate(n++, month == 1 ? from : from2); // 納品
			ps.setDate(n++, month == 12 ? to : to2); // 納品
			ps.executeUpdate();
		}
		// 納品書の無い月を〆たときに入れた印は、解除したら要らないので消す。
		// 実在の納品書を消さないよう、念のため ID が負のものに限る
		try (
			PreparedStatement ps = c.prepareStatement(
				"DELETE FROM T_指定納品書 WHERE ID < 0 AND 納品書日>=? AND 納品書日<?"
			);
		) {
			int n = 1;
			ps.setDate(n++, month == 1 ? from : from2); // 納品
			ps.setDate(n++, month == 12 ? to : to2); // 納品
			ps.executeUpdate();
		}
		return false;
	}
}