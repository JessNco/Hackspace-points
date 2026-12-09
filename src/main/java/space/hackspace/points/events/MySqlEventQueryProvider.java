package space.hackspace.points.events;

import org.springframework.integration.jdbc.store.channel.MySqlChannelMessageStoreQueryProvider;

/**
 * MySQL 8 / MariaDB 10.6+: Spring Integration's MySQL queries (poll with {@code FOR UPDATE SKIP LOCKED}), but the
 * DELETE of a polled message is forced onto the (REGION, GROUP_KEY, MESSAGE_ID) index.
 * <p>
 * Found on MariaDB 11.4: with the stock {@code DELETE ... WHERE MESSAGE_ID=? AND GROUP_KEY=? AND REGION=?} the
 * optimizer picks the primary key, whose (REGION, GROUP_KEY) prefix range covers every message of the queue, so
 * the DELETE waited for the row another instance had locked (SKIP LOCKED only applies to the SELECT) and competing
 * consumers ran one at a time. With the index the DELETE touches only its own row.
 */
public class MySqlEventQueryProvider extends MySqlChannelMessageStoreQueryProvider {

    @Override
    public String getDeleteMessageQuery() {
        return "DELETE m FROM %PREFIX%CHANNEL_MESSAGE m FORCE INDEX (%PREFIX%CHANNEL_MSG_DELETE_IDX) "
                + "where m.MESSAGE_ID=? and m.GROUP_KEY=? and m.REGION=?";
    }
}
